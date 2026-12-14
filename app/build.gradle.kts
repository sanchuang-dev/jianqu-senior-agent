import java.util.Base64
import java.security.KeyFactory
import java.security.spec.X509EncodedKeySpec
import java.security.interfaces.ECPublicKey
import java.security.AlgorithmParameters
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// These are public endpoint settings, not credentials. Missing endpoints are intentional
// until the backend exists; the corresponding remote build must remain gated.
fun endpointLiteral(name: String): String {
    val value = providers.gradleProperty(name).orElse(providers.environmentVariable(name))
        .orElse("").get().trim()
    require(value.none { it.isISOControl() || it == '"' || it == '\\' }) {
        "Invalid characters in $name"
    }
    return "\"$value\""
}

val testEndpoint = endpointLiteral("JIANQU_TEST_API_BASE_URL")
val prodEndpoint = endpointLiteral("JIANQU_PROD_API_BASE_URL")
fun licenseKeyLiteral(name: String): String {
    val value = endpointLiteral(name).removeSurrounding("\"")
    if (value.isEmpty()) return "\"\""
    val keys = value.split(",")
    require(keys.size in 1..4 && keys.distinct().size == keys.size) { "Invalid public key set: $name" }
    keys.forEach { encoded ->
        val der = Base64.getDecoder().decode(encoded)
        require(Base64.getEncoder().encodeToString(der) == encoded && der.size == 91) { "Invalid public key: $name" }
        val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(der)) as ECPublicKey
        val expected = AlgorithmParameters.getInstance("EC").apply { init(ECGenParameterSpec("secp256r1")) }.getParameterSpec(ECParameterSpec::class.java)
        require(key.params.curve == expected.curve && key.params.generator == expected.generator && key.params.order == expected.order && key.params.cofactor == expected.cofactor) { "Invalid P-256 public key: $name" }
    }
    return "\"$value\""
}
val testLicenseKeys = licenseKeyLiteral("JIANQU_TEST_LICENSE_PUBLIC_KEYS")
val prodLicenseKeys = licenseKeyLiteral("JIANQU_PROD_LICENSE_PUBLIC_KEYS")
require(testLicenseKeys == "\"\"" || prodLicenseKeys == "\"\"" || testLicenseKeys.removeSurrounding("\"").split(",").intersect(prodLicenseKeys.removeSurrounding("\"").split(",").toSet()).isEmpty()) { "TEST and PROD public keys must be distinct" }

android {
    namespace = "cn.sanchuang.jianqu"
    compileSdk = 35

    testBuildType = "localDevelopment"
    defaultConfig {
        testInstrumentationRunner = "cn.sanchuang.jianqu.device.IdentityInstrumentation"
        applicationId = "cn.sanchuang.jianqu"
        minSdk = 30
        targetSdk = 33
        versionCode = providers.environmentVariable("JIANQU_CI_VERSION_CODE").orNull?.takeIf { it.isNotBlank() }?.let {
            require(it.matches(Regex("[0-9]+")))
            it.toInt().also { code -> require(code in 10001..2100000000) }
        } ?: 4
        versionName = "0.2.2"
        buildConfigField("String", "TEST_API_BASE_URL", "\"\"")
        buildConfigField("String", "TEST_LICENSE_PUBLIC_KEYS", "\"\"")
        buildConfigField("String", "PROD_LICENSE_PUBLIC_KEYS", "\"\"")
        buildConfigField("String", "PROD_API_BASE_URL", "\"\"")
    }
    buildFeatures { buildConfig = true }
    buildTypes {
        getByName("debug") {
            buildConfigField("String", "BUILD_IDENTITY", "\"PREVIEW\"")
        }
        create("localDevelopment") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".development"
            versionNameSuffix = "-local"
            matchingFallbacks += listOf("debug")
            buildConfigField("String", "BUILD_IDENTITY", "\"DEV\"")
            buildConfigField("String", "TEST_API_BASE_URL", testEndpoint)
            buildConfigField("String", "TEST_LICENSE_PUBLIC_KEYS", testLicenseKeys)
            buildConfigField("String", "PROD_API_BASE_URL", prodEndpoint)
            buildConfigField("String", "PROD_LICENSE_PUBLIC_KEYS", prodLicenseKeys)
        }
        create("protoTest") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".test"
            versionNameSuffix = "-test"
            matchingFallbacks += listOf("debug")
            buildConfigField("String", "BUILD_IDENTITY", "\"TEST\"")
            buildConfigField("String", "TEST_API_BASE_URL", testEndpoint)
            buildConfigField("String", "TEST_LICENSE_PUBLIC_KEYS", testLicenseKeys)
        }
        getByName("release") {
            buildConfigField("String", "BUILD_IDENTITY", "\"PROD\"")
            buildConfigField("String", "PROD_API_BASE_URL", prodEndpoint)
            buildConfigField("String", "PROD_LICENSE_PUBLIC_KEYS", prodLicenseKeys)
        }
    }
    sourceSets {
        getByName("debug").java.srcDirs("src/preview/java", "src/demo/java")
        getByName("localDevelopment").java.srcDir("src/demo/java")
        getByName("debug").res.srcDir("src/demo/res")
        getByName("localDevelopment").res.srcDir("src/demo/res")
        getByName("protoTest").java.srcDir("src/remote/java")
        getByName("release").java.srcDir("src/remote/java")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.work:work-runtime:2.10.2")
    // Explicit one-shot HTTP requests, total call deadline, and strict JSON types.
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.nimbusds:nimbus-jose-jwt:10.11.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")
    // Pure QR encoder, no scanner, activity, permissions or external service.
    implementation("com.google.zxing:core:3.5.4")
    testImplementation("junit:junit:4.13.2")
}
