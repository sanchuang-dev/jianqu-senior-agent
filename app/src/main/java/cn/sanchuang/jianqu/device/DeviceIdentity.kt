package cn.sanchuang.jianqu.device

import cn.sanchuang.jianqu.environment.EndpointStatus
import cn.sanchuang.jianqu.environment.EnvironmentPolicy
import cn.sanchuang.jianqu.environment.RuntimeEnvironment
import java.security.MessageDigest
import java.util.Base64
import java.util.Locale
import java.util.UUID

/** A credential may only be used at the configured environment and canonical origin. */
internal class DeviceBinding private constructor(
    val environment: RuntimeEnvironment,
    val origin: String
) {
    val storageKey: String
        get() = MessageDigest.getInstance("SHA-256")
            .digest("${environment.name}\n$origin".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 0xff) }

    override fun equals(other: Any?): Boolean =
        other is DeviceBinding && environment == other.environment && origin == other.origin
    override fun hashCode(): Int = 31 * environment.hashCode() + origin.hashCode()

    companion object {
        fun from(policy: EnvironmentPolicy, environment: RuntimeEnvironment): DeviceBinding? {
            if (environment == RuntimeEnvironment.MOCK || !policy.identity.permits(environment)) return null
            val endpoint = policy.endpoint(environment) as? EndpointStatus.Configured ?: return null
            return DeviceBinding(environment, endpoint.baseUrl.removeSuffix("/"))
        }
    }
}

internal fun parseDeviceUuid(value: String): UUID? =
    try {
        UUID.fromString(value).takeIf { it.toString().equals(value, ignoreCase = true) }
    } catch (_: IllegalArgumentException) { null }

internal object PairingCode {
    private val pattern = Regex("[0123456789ABCDEFGHJKMNPQRSTVWXYZ]{12}")
    fun normalize(input: String): String? =
        input.filterNot { it == '-' || it == ' ' }.uppercase(Locale.ROOT)
            .takeIf { input.all { c -> c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == ' ' || c == '-' } && pattern.matches(it) }
}

/** Intentionally not a data class: diagnostics must not include the bearer. */
internal class DeviceCredential private constructor(
    val binding: DeviceBinding,
    val deviceId: UUID,
    val token: String
) {
    override fun toString() = "DeviceCredential(redacted)"

    companion object {
        fun parse(binding: DeviceBinding, deviceId: String, token: String): DeviceCredential? {
            val id = parseDeviceUuid(deviceId) ?: return null
            if (!token.matches(Regex("[A-Za-z0-9_-]{43,4096}={0,2}"))) return null
            val decoded = try { Base64.getUrlDecoder().decode(token) } catch (_: IllegalArgumentException) { return null }
            val valid = decoded.size >= 32
            decoded.fill(0)
            return if (valid) DeviceCredential(binding, id, token) else null
        }
    }
}
