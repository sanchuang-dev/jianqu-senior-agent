package cn.sanchuang.jianqu.device

import cn.sanchuang.jianqu.environment.*
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64
import java.util.UUID
import java.security.SecureRandom

class AdmissionWireTest {
    private val binding = DeviceBinding.from(EnvironmentPolicy(BuildIdentity.DEV,
        "https://test.example.invalid/", "https://prod.example.invalid/"), RuntimeEnvironment.TEST)!!
    private val id = UUID.randomUUID().toString()
    private val requestId = UUID.randomUUID().toString()
    private val credential = DeviceCredential.parse(binding, id,
        Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also { SecureRandom().nextBytes(it) }))!!
    private fun snapshot(state: String="ACTIVE", time: String="100000", expiry: String="200000",
                         revision: String="1", env: String="TEST", device: String=id) =
        """{"deviceId":"$device","environment":"$env","accessState":"$state","serverTime":$time,"leaseExpiresAt":$expiry,"revision":$revision}"""
    private fun error(code: String, rid: String=requestId) =
        """{"error":{"code":"$code","message":"Rejected","requestId":"$rid"}}"""
    private fun decode(status: Int, body: String, retry: String?=null, rid: String?=requestId,
                       noStore: Boolean=true, json: Boolean=true) =
        AdmissionWire.decode(credential,status,rid,noStore,json,retry,body)

    @Test fun onlyThreeConsistentServerStates() {
        assertEquals(RemoteLeaseState.ACTIVE,(decode(200,snapshot()) as AdmissionResult.Snapshot).state)
        assertEquals(RemoteLeaseState.NOT_RENTED,(decode(200,snapshot(state="NOT_RENTED",expiry="null")) as AdmissionResult.Snapshot).state)
        assertEquals(RemoteLeaseState.EXPIRED,(decode(200,snapshot(state="EXPIRED",expiry="100000")) as AdmissionResult.Snapshot).state)
        for (body in listOf(snapshot(state="OFFLINE_VALID"),snapshot(expiry="100000"),snapshot(expiry="null"),
            snapshot(state="NOT_RENTED"),snapshot(state="EXPIRED"),snapshot(env="PROD"),
            snapshot(device=UUID.randomUUID().toString()),snapshot(time="-1"),snapshot(revision="9007199254740992"),
            snapshot(revision="1.2"),snapshot(revision="\"1\""),snapshot(time="true")))
            assertTrue(decode(200,body) is AdmissionResult.Failed)
    }

    @Test fun onlyTrustedMatchingRejectionsAuthorizeCredentialCleanup() {
        val cases = listOf(Triple(401,"device_credential_invalid",AdmissionRejection.INVALID_CREDENTIAL),
            Triple(403,"device_credential_revoked",AdmissionRejection.REVOKED),
            Triple(403,"device_disabled",AdmissionRejection.DISABLED))
        for ((status,code,reason) in cases) {
            assertEquals(reason,(decode(status,error(code)) as AdmissionResult.Rejected).reason)
            for (r in listOf(decode(status,error(code),noStore=false),decode(status,error(code),json=false),
                decode(status,error(code),rid=null),decode(status,error(code,UUID.randomUUID().toString())),
                decode(404,error(code)))) assertTrue(r is AdmissionResult.Failed)
        }
        assertTrue(decode(401,error("session_expired")) is AdmissionResult.Failed)
        assertTrue(decode(403,"<html>forbidden</html>") is AdmissionResult.Failed)
        assertEquals(AdmissionFailure.ENVIRONMENT,(decode(409,error("environment_mismatch")) as AdmissionResult.Failed).reason)
    }

    @Test fun rateLimitAndNonContractResponsesFailClosed() {
        assertEquals(30L,(decode(429,error("rate_limited"),"30") as AdmissionResult.Failed).retrySeconds)
        for (delay in listOf(null,"-1","1.2","9223372036854775807"))
            assertEquals(AdmissionFailure.RESPONSE,(decode(429,error("rate_limited"),delay) as AdmissionResult.Failed).reason)
        for (status in listOf(201,204,301,302,307,308,404,503))
            assertTrue(decode(status,snapshot()) is AdmissionResult.Failed)
    }

    @Test fun deadlineConservativelyCountsRequestTimeAndHardCap() {
        val s=decode(200,snapshot()) as AdmissionResult.Snapshot
        assertEquals(76000L,AdmissionTrust.deadline(s,1000,6000))
        assertTrue(AdmissionTrust.isActive(76000,75999))
        assertFalse(AdmissionTrust.isActive(76000,76000))
        assertNull(AdmissionTrust.deadline(s,1000,16000))
        val short=decode(200,snapshot(expiry="100500")) as AdmissionResult.Snapshot
        assertEquals(1500L,AdmissionTrust.deadline(short,1000,1499))
        assertNull(AdmissionTrust.deadline(short,1000,1500))
        assertNull(AdmissionTrust.deadline(s,1000,999))
    }

    @Test fun sameRevisionNaturalExpiryNeverGrantsAccess() {
        val active=decode(200,snapshot(time="100000",expiry="100001")) as AdmissionResult.Snapshot
        val expired=decode(200,snapshot(state="EXPIRED",time="100001",expiry="100001")) as AdmissionResult.Snapshot
        assertEquals(active.revision,expired.revision)
        assertNull(AdmissionTrust.deadline(expired,1000,1000))
        val notRented=decode(200,snapshot(state="NOT_RENTED",expiry="null")) as AdmissionResult.Snapshot
        assertNull(AdmissionTrust.deadline(notRented,1000,1000))
    }

    @Test fun requestContainsOnlyScopedBearerAndFixedRoute() {
        val client = DeviceHttpsClient(binding)
        try {
            val request = client.admissionRequest(credential)
            assertEquals("GET", request.method)
            assertEquals("https://test.example.invalid/api/device/v1/admission", request.url.toString())
            assertEquals("TEST", request.header("X-Jianqu-Environment"))
            assertTrue(request.header("Authorization") == "Bearer " + credential.token)
            assertNull(request.body)
            assertNull(request.header("Cookie"))
            val other = DeviceBinding.from(EnvironmentPolicy(BuildIdentity.DEV,
                "https://other.example.invalid", ""), RuntimeEnvironment.TEST)!!
            val wrong = DeviceHttpsClient(other)
            try {
                try { wrong.admissionRequest(credential); fail("cross-origin request allowed") }
                catch (_: IllegalArgumentException) {}
            } finally { wrong.close() }
        } finally { client.close() }
    }

    @Test fun revisionRollbackAndSameRevisionContradictionsNeverExtendGrant() {
        val a=decode(200,snapshot(revision="2")) as AdmissionResult.Snapshot
        val old=decode(200,snapshot(revision="1")) as AdmissionResult.Snapshot
        val altered=decode(200,snapshot(revision="2",expiry="300000")) as AdmissionResult.Snapshot
        val earlier=decode(200,snapshot(revision="2",time="99999")) as AdmissionResult.Snapshot
        val expired=decode(200,snapshot(revision="2",time="200000",state="EXPIRED")) as AdmissionResult.Snapshot
        assertFalse(AdmissionTrust.accepts(a,old))
        assertFalse(AdmissionTrust.accepts(a,altered))
        assertFalse(AdmissionTrust.accepts(a,earlier))
        assertTrue(AdmissionTrust.accepts(a,expired))
        assertFalse(AdmissionTrust.accepts(expired,a))
        assertTrue(AdmissionTrust.accepts(a,decode(200,snapshot(revision="3",expiry="300000")) as AdmissionResult.Snapshot))
    }
}
