package cn.sanchuang.jianqu.device

import kotlinx.serialization.json.*

internal enum class RemoteLeaseState { NOT_RENTED, ACTIVE, EXPIRED }
internal enum class AdmissionRejection { INVALID_CREDENTIAL, REVOKED, DISABLED }
internal enum class AdmissionFailure { INPUT, ENVIRONMENT, LIMITED, NETWORK, TIMEOUT, TLS, RESPONSE, SERVER }

internal sealed interface AdmissionResult {
    class Snapshot internal constructor(
        val state: RemoteLeaseState,
        val serverTime: Long,
        val leaseExpiresAt: Long?,
        val revision: Long,
        val license: String? = null,
        val nonce: String? = null
    ) : AdmissionResult
    class Rejected(val reason: AdmissionRejection) : AdmissionResult
    class Failed(val reason: AdmissionFailure, val retrySeconds: Long = 0) : AdmissionResult
}

/** Only responses from the credential's bound HTTPS origin may be passed to this decoder. */
internal object AdmissionWire {
    private val json = Json { isLenient = false }
    private const val MAX_SAFE_INTEGER = 9007199254740991L
    private fun JsonObject.string(key: String): String? =
        (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonObject.safeInteger(key: String): Long? =
        (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.content
            ?.takeIf { it.matches(Regex("0|[1-9][0-9]*")) }
            ?.toLongOrNull()?.takeIf { it in 0..MAX_SAFE_INTEGER }

    fun decode(credential: DeviceCredential, status: Int, requestId: String?,
               noStore: Boolean, isJson: Boolean, retryAfter: String?, body: String): AdmissionResult {
        fun invalid() = AdmissionResult.Failed(AdmissionFailure.RESPONSE)
        if (status in 500..599) return AdmissionResult.Failed(AdmissionFailure.SERVER)
        if (!noStore || !isJson || requestId == null || parseDeviceUuid(requestId) == null) return invalid()
        val obj = try { json.parseToJsonElement(body) as? JsonObject ?: return invalid() }
            catch (_: IllegalArgumentException) { return invalid() }
        if (status == 200) {
            if (obj.string("environment") != credential.binding.environment.name ||
                parseDeviceUuid(obj.string("deviceId") ?: return invalid()) != credential.deviceId) return invalid()
            val state = RemoteLeaseState.entries.firstOrNull { it.name == obj.string("accessState") } ?: return invalid()
            val time = obj.safeInteger("serverTime") ?: return invalid()
            val revision = obj.safeInteger("revision") ?: return invalid()
            val expires = when (state) {
                RemoteLeaseState.NOT_RENTED -> {
                    if (obj["leaseExpiresAt"] != JsonNull) return invalid()
                    null
                }
                RemoteLeaseState.ACTIVE -> obj.safeInteger("leaseExpiresAt")?.takeIf { it > time } ?: return invalid()
                RemoteLeaseState.EXPIRED -> obj.safeInteger("leaseExpiresAt")?.takeIf { it <= time } ?: return invalid()
            }
            return AdmissionResult.Snapshot(state, time, expires, revision)
        }
        val error = obj["error"] as? JsonObject ?: return invalid()
        if (error.string("requestId") != requestId || error.string("message").isNullOrBlank()) return invalid()
        return when (status to error.string("code")) {
            401 to "device_credential_invalid" -> AdmissionResult.Rejected(AdmissionRejection.INVALID_CREDENTIAL)
            403 to "device_credential_revoked" -> AdmissionResult.Rejected(AdmissionRejection.REVOKED)
            403 to "device_disabled" -> AdmissionResult.Rejected(AdmissionRejection.DISABLED)
            400 to "invalid_input" -> AdmissionResult.Failed(AdmissionFailure.INPUT)
            409 to "environment_mismatch" -> AdmissionResult.Failed(AdmissionFailure.ENVIRONMENT)
            429 to "rate_limited" -> {
                val seconds = retryAfter?.takeIf { it.matches(Regex("[0-9]+")) }?.toLongOrNull()
                    ?.takeIf { it in 0..(Long.MAX_VALUE / 2000) } ?: return invalid()
                AdmissionResult.Failed(AdmissionFailure.LIMITED, seconds)
            }
            else -> invalid()
        }
    }
}
