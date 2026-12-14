package cn.sanchuang.jianqu.device

import cn.sanchuang.jianqu.BuildConfig
import cn.sanchuang.jianqu.environment.RuntimeEnvironment
import com.nimbusds.jwt.SignedJWT
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.crypto.ECDSAVerifier
import kotlinx.serialization.json.*
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.interfaces.ECPublicKey
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

internal class LicenseKeys(private val keys: Map<String, ECPublicKey>) {
    fun find(kid: String?) = keys[kid]
    companion object {
        fun from(encoded: String): LicenseKeys {
            val keys = encoded.split(',').filter { it.isNotBlank() }.associate { value ->
                val der = Base64.getDecoder().decode(value)
                val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(der)) as ECPublicKey
                require(key.params.curve.field.fieldSize == 256)
                Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(der)) to key
            }
            return LicenseKeys(keys)
        }
        fun configured(binding: DeviceBinding): LicenseKeys = try {
            from(if (binding.environment == RuntimeEnvironment.TEST) BuildConfig.TEST_LICENSE_PUBLIC_KEYS else BuildConfig.PROD_LICENSE_PUBLIC_KEYS)
        } catch (_: Exception) { LicenseKeys(emptyMap()) }
    }
}

internal object LeaseLicense {
    const val MAX_MS = 86_400_000L
    private const val MAX_SAFE = 9_007_199_254_740_991L
    private val json = Json { isLenient = false }
    fun binding(credential: DeviceCredential) = MessageDigest.getInstance("SHA-256")
        .digest(("jianqu-lease-v1:" + credential.token).toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it.toInt() and 255) }
    private fun JsonObject.str(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonObject.num(key: String) = (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.content
        ?.takeIf { it.matches(Regex("0|[1-9][0-9]*")) }?.toLongOrNull()?.takeIf { it in 0..MAX_SAFE }
    private val claimNames = setOf("iss","aud","sub","installationId","environment","credentialBinding","nonce","revision","serverTime","leaseExpiresAt","iat","exp")
    fun verify(token: String, credential: DeviceCredential, installation: String, nonce: String,
               snapshot: AdmissionResult.Snapshot, keys: LicenseKeys): Long? = try {
        require(token.length <= 8192 && token.matches(Regex("[A-Za-z0-9_-]+[.][A-Za-z0-9_-]+[.][A-Za-z0-9_-]+")))
        val jwt = SignedJWT.parse(token)
        require(jwt.header.toJSONObject().keys == setOf("alg","typ","kid") && jwt.header.algorithm == JWSAlgorithm.ES256 &&
            jwt.header.type?.toString() == "jianqu-lease+jwt")
        val key = requireNotNull(keys.find(jwt.header.keyID))
        require(jwt.verify(ECDSAVerifier(key)))
        val c = json.parseToJsonElement(jwt.payload.toString()).jsonObject
        require(c.keys == claimNames && c.str("iss") == "jianqu-bcm" && c.str("aud") == "jianqu-home" &&
            c.str("sub") == credential.deviceId.toString() && c.str("installationId") == installation &&
            parseDeviceUuid(installation)?.version() == 4 && c.str("environment") == credential.binding.environment.name &&
            c.str("credentialBinding") == binding(credential) && c.str("nonce") == nonce &&
            parseDeviceUuid(nonce)?.version() == 4 && c.num("revision") == snapshot.revision &&
            c.num("serverTime") == snapshot.serverTime && c.num("leaseExpiresAt") == snapshot.leaseExpiresAt &&
            snapshot.state == RemoteLeaseState.ACTIVE)
        val time = snapshot.serverTime
        val leaseEnd = requireNotNull(snapshot.leaseExpiresAt)
        require(time in 0..MAX_SAFE && leaseEnd in 0..MAX_SAFE && leaseEnd > time)
        val exp = requireNotNull(c.num("exp"))
        require(c.num("iat") == time / 1000 && exp == minOf(time + MAX_MS, leaseEnd) / 1000)
        (exp * 1000 - time).takeIf { it in 1..MAX_MS }
    } catch (_: Exception) { null }

    fun deadline(start: Long, received: Long, span: Long, boot: Int): Long? {
        if (boot < 0 || start < 0 || received < start || received - start >= AdmissionTrust.REQUEST_TIMEOUT_MS ||
            span !in 1..MAX_MS || start > Long.MAX_VALUE - span) return null
        return (start + span).takeIf { received < it }
    }
    fun fresh(previous: AdmissionResult.Snapshot?, next: AdmissionResult.Snapshot): Boolean =
        (previous == null || next.serverTime >= previous.serverTime) && AdmissionTrust.accepts(previous, next)
}
