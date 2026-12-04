package cn.sanchuang.jianqu.device

import kotlinx.serialization.json.*
import java.util.UUID

internal enum class EnrollmentFailure(val hint: String) {
    INPUT("配对码格式不正确，请检查后重新输入。"),
    CODE("配对码无效或已使用，请联系运营人员核实并获取新码。"),
    ENVIRONMENT("后台环境与本机配置不一致，请联系设备提供方。"),
    LIMITED("尝试次数过多，请等待后再操作。"),
    NETWORK("网络连接失败，配对结果无法确认。"),
    TIMEOUT("请求超时，配对结果无法确认。"),
    TLS("无法验证服务器证书或安全连接，配对结果无法确认。"),
    RESPONSE("服务器响应异常，配对结果无法确认。"),
    SERVER("后台暂时不可用，配对结果无法确认。")
}

internal sealed interface EnrollmentResult {
    class SavedCandidate(val credential: DeviceCredential) : EnrollmentResult
    class NotConsumed(val failure: EnrollmentFailure, val retrySeconds: Long = 0) : EnrollmentResult
    class Uncertain(val failure: EnrollmentFailure) : EnrollmentResult
}

/** Strict wire types; never surface response text or secrets in diagnostic strings. */
internal object EnrollmentWire {
    private val json = Json { isLenient = false }
    private const val MAX_SAFE_INTEGER = 9007199254740991L

    fun body(code: String, installationId: String): String {
        require(PairingCode.normalize(code) == code && parseDeviceUuid(installationId)?.version() == 4)
        return buildJsonObject {
            put("pairingCode", code)
            put("installationId", installationId)
        }.toString()
    }

    private fun JsonObject.string(key: String): String? =
        (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonObject.safeTime(key: String): Long? =
        (get(key) as? JsonPrimitive)?.takeUnless { it.isString }
            ?.content?.takeIf { it.matches(Regex("0|[1-9][0-9]*")) }
            ?.toLongOrNull()?.takeIf { it in 0..MAX_SAFE_INTEGER }

    fun decode(binding: DeviceBinding, status: Int, requestId: String?,
               noStore: Boolean, isJson: Boolean, retryAfter: String?, body: String): EnrollmentResult {
        fun invalid() = EnrollmentResult.Uncertain(EnrollmentFailure.RESPONSE)
        if (status in 500..599) return EnrollmentResult.Uncertain(EnrollmentFailure.SERVER)
        if (!noStore || !isJson || requestId == null || parseDeviceUuid(requestId) == null) return invalid()
        val obj = try { json.parseToJsonElement(body) as? JsonObject ?: return invalid() }
            catch (_: IllegalArgumentException) { return invalid() }
        if (status == 201) {
            if (obj.string("environment") != binding.environment.name || obj.safeTime("serverTime") == null) return invalid()
            val credential = DeviceCredential.parse(binding, obj.string("deviceId") ?: return invalid(),
                obj.string("deviceToken") ?: return invalid()) ?: return invalid()
            return EnrollmentResult.SavedCandidate(credential)
        }
        val error = obj["error"] as? JsonObject ?: return invalid()
        if (error.string("requestId") != requestId || error.string("message").isNullOrBlank()) return invalid()
        return when (status to error.string("code")) {
            400 to "invalid_input" -> EnrollmentResult.NotConsumed(EnrollmentFailure.INPUT)
            401 to "pairing_code_invalid" -> EnrollmentResult.NotConsumed(EnrollmentFailure.CODE)
            409 to "environment_mismatch" -> EnrollmentResult.NotConsumed(EnrollmentFailure.ENVIRONMENT)
            429 to "rate_limited" -> {
                val seconds = retryAfter?.takeIf { it.matches(Regex("[0-9]+")) }?.toLongOrNull()
                    ?.takeIf { it in 0..(Long.MAX_VALUE / 2000) } ?: return invalid()
                EnrollmentResult.NotConsumed(EnrollmentFailure.LIMITED, seconds)
            }
            else -> invalid()
        }
    }
}
