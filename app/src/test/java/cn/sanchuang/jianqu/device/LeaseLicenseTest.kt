package cn.sanchuang.jianqu.device

import cn.sanchuang.jianqu.environment.*
import com.nimbusds.jose.*
import com.nimbusds.jose.crypto.ECDSASigner
import com.nimbusds.jose.util.JSONObjectUtils
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.interfaces.ECPrivateKey
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class LeaseLicenseTest {
    private val binding = DeviceBinding.from(EnvironmentPolicy(BuildIdentity.DEV,"https://test.example.invalid",""),RuntimeEnvironment.TEST)!!
    private val credential = DeviceCredential.parse(binding,UUID.randomUUID().toString(),Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32){1}))!!
    private val installation = UUID.randomUUID().toString()
    private val nonce = UUID.randomUUID().toString()
    private val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    private val keys = LicenseKeys.from(Base64.getEncoder().encodeToString(pair.public.encoded))
    private val kid = Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(pair.public.encoded))
    private val snapshot = AdmissionResult.Snapshot(RemoteLeaseState.ACTIVE,1_000_123L,1_000_123L+2*LeaseLicense.MAX_MS,8L)
    private fun token(overrides: Map<String,Any> = emptyMap(), keyId: String = kid): String {
        val claims = mapOf<String,Any>("iss" to "jianqu-bcm","aud" to "jianqu-home","sub" to credential.deviceId.toString(),
            "installationId" to installation,"environment" to "TEST","credentialBinding" to LeaseLicense.binding(credential),
            "nonce" to nonce,"revision" to snapshot.revision,"serverTime" to snapshot.serverTime,"leaseExpiresAt" to snapshot.leaseExpiresAt!!,
            "iat" to snapshot.serverTime/1000,"exp" to (snapshot.serverTime+LeaseLicense.MAX_MS)/1000) + overrides
        val jws=JWSObject(JWSHeader.Builder(JWSAlgorithm.ES256).type(JOSEObjectType("jianqu-lease+jwt")).keyID(keyId).build(),
            Payload(JSONObjectUtils.toJSONString(claims)))
        jws.sign(ECDSASigner(pair.private as ECPrivateKey))
        return jws.serialize()
    }
    private fun verify(raw: String, expectedNonce: String=nonce, trusted: LicenseKeys=keys) =
        LeaseLicense.verify(raw,credential,installation,expectedNonce,snapshot,trusted)
    @Test fun signedLeaseCountsRequestTimeAndDoesNotStopAt75Seconds() {
        val span = verify(token())!!
        assertEquals(86_399_877L,span)
        val deadline=LeaseLicense.deadline(1000,1200,span,80)!!
        assertTrue(AdmissionTrust.isActive(deadline,77_000))
        assertFalse(AdmissionTrust.isActive(deadline,deadline))
        assertNull(LeaseLicense.deadline(1000,16_000,span,80))
        assertNull(LeaseLicense.deadline(1000,1200,span,-1))
        assertNull(LeaseLicense.deadline(1000,999,span,80))
    }
    @Test fun rejectsWrongContextAndTamperedToken() {
        for ((k,v) in mapOf<String,Any>("iss" to "bad","aud" to "api","sub" to UUID.randomUUID().toString(),
            "installationId" to UUID.randomUUID().toString(),"environment" to "PROD","credentialBinding" to "bad",
            "nonce" to UUID.randomUUID().toString(),"revision" to 7L,"serverTime" to 1000122L,
            "leaseExpiresAt" to 99L,"iat" to 1001L,"exp" to 999999999L)) assertNull(k,verify(token(mapOf(k to v))))
        assertNull(verify(token(keyId="wrong")))
        assertNull(verify(token(),UUID.randomUUID().toString()))
        assertNull(verify(token(),trusted=LicenseKeys.from("")))
        val raw=token()
        val parts=raw.split('.')
        val sig=Base64.getUrlDecoder().decode(parts[2]);sig[0]=(sig[0].toInt() xor 1).toByte()
        assertNull(verify(parts[0]+"."+parts[1]+"."+Base64.getUrlEncoder().withoutPadding().encodeToString(sig)))
    }
    @Test fun cachedGrantNeverReanchorsAcrossProcessOrBoot() {
        val raw=token()
        val record=LeaseLicenseStore.Record(snapshot,raw,nonce,80,1000)
        val originalEnd=1000L+86_399_877L
        assertEquals(originalEnd,record.deadline(credential,installation,keys,80,77_000))
        assertEquals(originalEnd,record.deadline(credential,installation,keys,80,1_000_000))
        assertNull(record.deadline(credential,installation,keys,81,77_000))
        assertNull(record.deadline(credential,installation,keys,-1,77_000))
        assertNull(record.deadline(credential,installation,keys,80,999))
        assertNull(record.deadline(credential,installation,keys,80,originalEnd))
        assertNull(record.deadline(credential,UUID.randomUUID().toString(),keys,80,77_000))
    }
    @Test fun shortLeaseCannotExtendPastRealExpiry() {
        val short=AdmissionResult.Snapshot(RemoteLeaseState.ACTIVE,snapshot.serverTime,snapshot.serverTime+1500,snapshot.revision)
        val exp=short.leaseExpiresAt!!/1000
        val raw=token(mapOf("leaseExpiresAt" to short.leaseExpiresAt,"exp" to exp))
        val span=LeaseLicense.verify(raw,credential,installation,nonce,short,keys)!!
        assertEquals(877L,span)
        assertEquals(1877L,LeaseLicense.deadline(1000,1200,span,80))
        assertNull(LeaseLicense.deadline(1000,1877,span,80))
        assertNull(LeaseLicense.verify(token(mapOf("leaseExpiresAt" to short.leaseExpiresAt,"exp" to exp+1)),credential,installation,nonce,short,keys))
    }
    @Test fun noClockRollbackEvenWithNewRevision() {
        assertFalse(LeaseLicense.fresh(snapshot,AdmissionResult.Snapshot(RemoteLeaseState.ACTIVE,snapshot.serverTime-1,snapshot.leaseExpiresAt,9)))
        assertFalse(LeaseLicense.fresh(snapshot,AdmissionResult.Snapshot(RemoteLeaseState.ACTIVE,snapshot.serverTime+1,snapshot.leaseExpiresAt,7)))
        assertTrue(LeaseLicense.fresh(snapshot,AdmissionResult.Snapshot(RemoteLeaseState.ACTIVE,snapshot.serverTime+1,snapshot.leaseExpiresAt,8)))
    }
}
