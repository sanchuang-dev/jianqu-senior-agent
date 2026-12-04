package cn.sanchuang.jianqu.device

import cn.sanchuang.jianqu.environment.*
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64
import java.util.UUID
import java.security.SecureRandom
import okio.Buffer
import kotlinx.serialization.json.*

class EnrollmentWireTest {
    private val binding = DeviceBinding.from(EnvironmentPolicy(BuildIdentity.DEV,
        "https://test.example.invalid/", "https://prod.example.invalid/"), RuntimeEnvironment.TEST)!!
    private val id = UUID.randomUUID().toString()
    private val requestId = UUID.randomUUID().toString()
    private val token = Base64.getUrlEncoder().withoutPadding()
        .encodeToString(ByteArray(32).also { SecureRandom().nextBytes(it) })
    private fun success(env: String = "TEST", time: String = "1796353200000", device: String = id, secret: String = token) =
        """{"deviceId":"$device","deviceToken":"$secret","environment":"$env","serverTime":$time}"""
    private fun error(code: String, rid: String = requestId) =
        """{"error":{"code":"$code","message":"Rejected","requestId":"$rid"}}"""
    private fun decode(status: Int, body: String, retry: String? = null,
                       rid: String? = requestId, noStore: Boolean = true, json: Boolean = true) =
        EnrollmentWire.decode(binding, status, rid, noStore, json, retry, body)

    @Test fun valid201ReturnsCredentialNotAuthorization() {
        val result = decode(201, success()) as EnrollmentResult.SavedCandidate
        assertEquals(binding, result.credential.binding)
        assertEquals(id, result.credential.deviceId.toString())
        assertTrue(result.credential.token == token)
    }

    @Test fun invalidSuccessCannotCreateCredential() {
        for (body in listOf(success(env="PROD"), success(time="-1"), success(time="9007199254740992"),
            success(time="1.25"), success(time="true"), success(time="\"123\""), success(device="invalid"),
            success(secret="short"), success() + " trailing", "{}"))
            assertTrue(decode(201, body) is EnrollmentResult.Uncertain)
        assertTrue(decode(201, success(), noStore=false) is EnrollmentResult.Uncertain)
        assertTrue(decode(201, success(), json=false) is EnrollmentResult.Uncertain)
        assertTrue(decode(201, success(), rid=null) is EnrollmentResult.Uncertain)
    }

    @Test fun onlyMatchingRejectionsProveNonConsumption() {
        val cases = listOf(Triple(400, "invalid_input", EnrollmentFailure.INPUT),
            Triple(401,"pairing_code_invalid",EnrollmentFailure.CODE),
            Triple(409,"environment_mismatch",EnrollmentFailure.ENVIRONMENT))
        for ((status, code, reason) in cases) {
            assertEquals(reason, (decode(status, error(code)) as EnrollmentResult.NotConsumed).failure)
            assertTrue(decode(status+1, error(code)) is EnrollmentResult.Uncertain)
            assertTrue(decode(status, error(code, UUID.randomUUID().toString())) is EnrollmentResult.Uncertain)
            assertTrue(decode(status, error(code), noStore=false) is EnrollmentResult.Uncertain)
        }
        for (status in listOf(200, 204, 301, 302, 307, 308, 403, 404, 422, 500, 503))
            assertTrue(decode(status, error("pairing_code_invalid")) is EnrollmentResult.Uncertain)
    }

    @Test fun rateLimitRequiresValidDelay() {
        val result = decode(429, error("rate_limited"), "60") as EnrollmentResult.NotConsumed
        assertEquals(60L, result.retrySeconds)
        for (value in listOf(null, "-1", "tomorrow", "1.2", "9223372036854775807"))
            assertTrue(decode(429, error("rate_limited"), value) is EnrollmentResult.Uncertain)
    }

    @Test fun fixedRouteAndOneShotBodyWithoutAuthorizationOrCookies() {
        val client = DeviceHttpsClient(binding)
        try {
            val request = client.enrollmentRequest("1234ABCD5678", id)
            assertEquals("https://test.example.invalid/api/device/v1/enroll", request.url.toString())
            assertEquals("POST", request.method)
            assertEquals(listOf("TEST"), request.headers.values("X-Jianqu-Environment"))
            assertNull(request.header("Authorization"))
            assertNull(request.header("Cookie"))
            assertTrue(request.body!!.isOneShot())
            val buffer = Buffer()
            request.body!!.writeTo(buffer)
            val json = Json.parseToJsonElement(buffer.readUtf8()).jsonObject
            assertEquals(setOf("pairingCode","installationId"), json.keys)
            assertEquals("1234ABCD5678", json["pairingCode"]!!.jsonPrimitive.content)
        } finally { client.close() }
    }

}
