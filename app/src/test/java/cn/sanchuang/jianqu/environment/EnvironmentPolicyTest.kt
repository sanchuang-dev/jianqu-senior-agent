package cn.sanchuang.jianqu.environment

import cn.sanchuang.jianqu.BuildConfig
import org.junit.Assert.*
import org.junit.Test

class EnvironmentPolicyTest {
    @Test fun identityMatrix() {
        assertEquals(RuntimeEnvironment.MOCK, BuildIdentity.DEV.defaultEnvironment)
        assertEquals(RuntimeEnvironment.entries.toSet(), BuildIdentity.DEV.allowed)
        assertEquals(setOf(RuntimeEnvironment.TEST), BuildIdentity.TEST.allowed)
        assertEquals(RuntimeEnvironment.TEST, BuildIdentity.TEST.defaultEnvironment)
        assertEquals(setOf(RuntimeEnvironment.PROD), BuildIdentity.PROD.allowed)
        assertEquals(RuntimeEnvironment.PROD, BuildIdentity.PROD.defaultEnvironment)
        assertNull(BuildIdentity.PREVIEW.defaultEnvironment)
        assertTrue(BuildIdentity.PREVIEW.allowed.isEmpty())
    }

    @Test fun endpointsAreSeparatedAndValidated() {
        val policy = EnvironmentPolicy(BuildIdentity.DEV, "https://proto.example.com", "https://api.example.com/")
        assertEquals(EndpointStatus.NotApplicable, policy.endpoint(RuntimeEnvironment.MOCK))
        assertEquals(EndpointStatus.Configured("https://proto.example.com/"), policy.endpoint(RuntimeEnvironment.TEST))
        assertEquals(EndpointStatus.Configured("https://api.example.com/"), policy.endpoint(RuntimeEnvironment.PROD))
        assertEquals(EndpointStatus.Missing, EnvironmentPolicy(BuildIdentity.TEST, "", "").endpoint(RuntimeEnvironment.TEST))
        listOf("http://example.com", "https://localhost", "https://127.0.0.1", "https://host.local",
            "https://user@example.com", "https://example.com?token=x", "https://example.com#fragment", "broken")
            .forEach { url ->
                assertEquals(url, EndpointStatus.Invalid, EnvironmentPolicy(BuildIdentity.PROD, "", url).endpoint(RuntimeEnvironment.PROD))
            }
    }

    @Test fun rejectsPathsAndCanonicalOriginCollision() {
        listOf("https://example.com/api", "https://example.com//", "https://example.com/%2F",
            "https://example.com/.", "https://example.com:", "https://example.com.",
            "https://[::1]", "https://127.1", "https://0x7f.0.0.1").forEach { url ->
            assertEquals(url, EndpointStatus.Invalid, EnvironmentPolicy(BuildIdentity.TEST, url, "").endpoint(RuntimeEnvironment.TEST))
        }
        val collision = EnvironmentPolicy(BuildIdentity.DEV, "HTTPS://EXAMPLE.COM:443/", "https://example.com")
        assertEquals(EndpointStatus.Invalid, collision.endpoint(RuntimeEnvironment.TEST))
        assertEquals(EndpointStatus.Invalid, collision.endpoint(RuntimeEnvironment.PROD))
        val distinct = EnvironmentPolicy(BuildIdentity.DEV, "HTTPS://EXAMPLE.COM:443/", "https://example.com:8443")
        assertEquals(EndpointStatus.Configured("https://example.com/"), distinct.endpoint(RuntimeEnvironment.TEST))
        assertEquals(EndpointStatus.Configured("https://example.com:8443/"), distinct.endpoint(RuntimeEnvironment.PROD))
    }

    @Test(expected = IllegalArgumentException::class)
    fun fixedBuildCannotSelectAnotherEnvironment() {
        EnvironmentPolicy(BuildIdentity.TEST, "", "").endpoint(RuntimeEnvironment.PROD)
    }

    @Test fun compiledVariantIdentityAndEndpointExposure() {
        val identity = BuildEnvironment.policy.identity
        val expected = when (BuildConfig.BUILD_TYPE) {
            "localDevelopment" -> BuildIdentity.DEV
            "protoTest" -> BuildIdentity.TEST
            "release" -> BuildIdentity.PROD
            "debug" -> BuildIdentity.PREVIEW
            else -> error("Unexpected build type")
        }
        assertEquals(expected, identity)
        assertEquals(when (identity) {
            BuildIdentity.DEV -> "cn.sanchuang.jianqu.development"
            BuildIdentity.TEST -> "cn.sanchuang.jianqu.test"
            else -> "cn.sanchuang.jianqu"
        }, BuildConfig.APPLICATION_ID)
        if (identity == BuildIdentity.TEST || identity == BuildIdentity.PREVIEW) assertEquals("", BuildConfig.PROD_API_BASE_URL)
        if (identity == BuildIdentity.PROD || identity == BuildIdentity.PREVIEW) assertEquals("", BuildConfig.TEST_API_BASE_URL)
    }
}
