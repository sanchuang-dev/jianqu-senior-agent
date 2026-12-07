package cn.sanchuang.jianqu.environment

import java.net.URI

internal enum class RuntimeEnvironment { MOCK, TEST, PROD }

internal enum class BuildIdentity(val defaultEnvironment: RuntimeEnvironment?, val allowed: Set<RuntimeEnvironment>) {
    PREVIEW(null, emptySet()),
    DEV(RuntimeEnvironment.MOCK, RuntimeEnvironment.entries.toSet()),
    TEST(RuntimeEnvironment.TEST, setOf(RuntimeEnvironment.TEST)),
    PROD(RuntimeEnvironment.PROD, setOf(RuntimeEnvironment.PROD));

    fun permits(environment: RuntimeEnvironment) = environment in allowed
}

internal sealed interface EndpointStatus {
    data object NotApplicable : EndpointStatus
    data object Missing : EndpointStatus
    data object Invalid : EndpointStatus
    data class Configured(val baseUrl: String) : EndpointStatus
}

internal class EnvironmentPolicy(
    val identity: BuildIdentity,
    private val testUrl: String,
    private val prodUrl: String
) {
    fun endpoint(environment: RuntimeEnvironment): EndpointStatus {
        require(identity.permits(environment)) { "Environment not allowed for this build" }
        if (environment == RuntimeEnvironment.MOCK) return EndpointStatus.NotApplicable
        val selected = parseOrigin(if (environment == RuntimeEnvironment.TEST) testUrl else prodUrl)
        if (identity == BuildIdentity.DEV && selected is EndpointStatus.Configured &&
            parseOrigin(if (environment == RuntimeEnvironment.TEST) prodUrl else testUrl) == selected
        ) return EndpointStatus.Invalid
        return selected
    }

    private fun parseOrigin(raw: String): EndpointStatus {
        val value = raw.trim()
        if (value.isEmpty()) return EndpointStatus.Missing
        val uri = try { URI(value) } catch (_: java.net.URISyntaxException) {
            return EndpointStatus.Invalid
        }
        val host = uri.host?.lowercase(java.util.Locale.ROOT) ?: return EndpointStatus.Invalid
        if (!uri.scheme.equals("https", ignoreCase = true) ||
            uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null ||
            host == "localhost" || host.endsWith(".localhost") || host.endsWith(".local") ||
            (uri.rawPath != "" && uri.rawPath != "/") ||
            host.endsWith('.') || !host.contains('.') || host.contains(':') ||
            !host.substringAfterLast('.').matches(Regex("[a-z][a-z0-9-]*")) ||
            (uri.port != -1 && uri.port !in 1..65535) ||
            uri.rawAuthority?.endsWith(':') == true
        ) return EndpointStatus.Invalid
        val port = if (uri.port == -1 || uri.port == 443) "" else ":${uri.port}"
        return EndpointStatus.Configured("https://$host$port/")
    }
}
