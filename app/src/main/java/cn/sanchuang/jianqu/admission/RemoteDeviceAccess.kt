package cn.sanchuang.jianqu.admission

import android.content.Context
import cn.sanchuang.jianqu.device.DeviceBinding
import cn.sanchuang.jianqu.device.DevicePairing
import cn.sanchuang.jianqu.environment.BuildEnvironment
import cn.sanchuang.jianqu.environment.EndpointStatus
import cn.sanchuang.jianqu.environment.RuntimeEnvironment

/** Enrollment is not rental authorization. ENV-03B will implement trusted admission. */
internal fun remoteDeviceAccess(context: Context, environment: RuntimeEnvironment): DeviceAccessSource {
    check(environment != RuntimeEnvironment.MOCK)
    val label = if (environment == RuntimeEnvironment.TEST) "Proto 测试环境" else "生产环境"
    val policy = BuildEnvironment.policy
    val pairing = DeviceBinding.from(policy, environment)?.let { DevicePairing(context, it) }
    val reason = when (policy.endpoint(environment)) {
        EndpointStatus.Missing -> "后台地址未配置"
        EndpointStatus.Invalid -> "后台地址配置无效"
        is EndpointStatus.Configured -> "设备准入验证尚未接入"
        EndpointStatus.NotApplicable -> error("Remote environment requires an endpoint")
    }
    return object : DeviceAccessSource {
        override fun current() = DeviceAccess.OFFLINE_BLOCKED
        override fun requestRefresh(delivered: () -> Unit) = delivered()
        override fun pairing() = pairing
        override val gateMessage = "$label · $reason"
        override fun close() { pairing?.close() }
    }
}
