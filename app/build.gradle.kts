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
            buildConfigField("String", "PROD_API_BASE_URL", prodEndpoint)
        }
        create("protoTest") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".test"
            versionNameSuffix = "-test"
            matchingFallbacks += listOf("debug")
            buildConfigField("String", "BUILD_IDENTITY", "\"TEST\"")
            buildConfigField("String", "TEST_API_BASE_URL", testEndpoint)
        }
        getByName("release") {
            buildConfigField("String", "BUILD_IDENTITY", "\"PROD\"")
            buildConfigField("String", "PROD_API_BASE_URL", prodEndpoint)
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
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")
    // Pure QR encoder, no scanner, activity, permissions or external service.
    implementation("com.google.zxing:core:3.5.4")
    testImplementation("junit:junit:4.13.2")
}
