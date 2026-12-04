package cn.sanchuang.jianqu.environment

/** Runtime selection and callback ownership, independent of Android. */
internal class EnvironmentSelection(private val policy: EnvironmentPolicy, saved: String?) {
    val invalidSavedSelection = policy.identity == BuildIdentity.DEV && saved != null &&
        RuntimeEnvironment.entries.none { it.name == saved && policy.identity.permits(it) }
    var environment: RuntimeEnvironment? = if (policy.identity == BuildIdentity.DEV)
        RuntimeEnvironment.entries.firstOrNull { it.name == saved && policy.identity.permits(it) }
            ?: policy.identity.defaultEnvironment
    else policy.identity.defaultEnvironment
        private set
    var generation: Long = 0
        private set

    fun rejection(target: RuntimeEnvironment, pending: Boolean): String? = when {
        policy.identity != BuildIdentity.DEV || !policy.identity.permits(target) -> "当前构建不允许切换环境"
        target == environment -> null
        pending -> "请先退出或取消当前模拟订单，再切换环境"
        policy.endpoint(target) == EndpointStatus.Missing -> "后台地址未配置，保留当前环境"
        policy.endpoint(target) == EndpointStatus.Invalid -> "后台地址配置无效，保留当前环境"
        else -> null
    }

    fun switch(target: RuntimeEnvironment, pending: Boolean): Boolean {
        if (rejection(target, pending) != null || target == environment) return false
        environment = target
        generation++
        return true
    }

    fun owns(epoch: Long, environment: RuntimeEnvironment?) =
        generation == epoch && this.environment == environment

    fun namespace(domain: String): String = "${environment?.name?.lowercase() ?: "preview"}_$domain"
}
