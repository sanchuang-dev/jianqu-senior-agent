package cn.sanchuang.jianqu.environment

import cn.sanchuang.jianqu.BuildConfig

internal object BuildEnvironment {
    val policy = EnvironmentPolicy(
        BuildIdentity.valueOf(BuildConfig.BUILD_IDENTITY),
        BuildConfig.TEST_API_BASE_URL,
        BuildConfig.PROD_API_BASE_URL
    )
}
