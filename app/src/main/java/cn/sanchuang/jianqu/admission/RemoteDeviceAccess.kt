package cn.sanchuang.jianqu.admission

import cn.sanchuang.jianqu.environment.BuildEnvironment
import cn.sanchuang.jianqu.environment.EndpointStatus
import cn.sanchuang.jianqu.environment.RuntimeEnvironment

/** No trusted backend contract yet. Never authorizes using local prototype state. */
internal fun remoteDeviceAccess(environment: RuntimeEnvironment): DeviceAccessSource {
    check(environment != RuntimeEnvironment.MOCK)
    val label = if (environment == RuntimeEnvironment.TEST) "Proto 测试环境" else "生产环境"
    val reason = when (BuildEnvironment.policy.endpoint(environment)) {
        EndpointStatus.Missing -> "后台地址未配置"
        EndpointStatus.Invalid -> "后台地址配置无效"
        is EndpointStatus.Configured -> "后台准入接口尚未接入"
        EndpointStatus.NotApplicable -> error("Remote environment requires an endpoint")
    }
    return object : DeviceAccessSource {
        override fun current() = DeviceAccess.OFFLINE_BLOCKED
        override fun requestRefresh(delivered: () -> Unit) = delivered()
        override val gateMessage = "$label · $reason"
    }
}
