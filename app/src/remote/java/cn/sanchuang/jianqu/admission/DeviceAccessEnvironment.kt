package cn.sanchuang.jianqu.admission

import android.content.Context
import cn.sanchuang.jianqu.environment.BuildEnvironment
import cn.sanchuang.jianqu.environment.EndpointStatus
import cn.sanchuang.jianqu.environment.RuntimeEnvironment

/** Fixed remote identities cannot authorize access until a trusted provider is implemented. */
internal object DeviceAccessEnvironment {
    fun open(context: Context): DeviceAccessSource {
        val policy = BuildEnvironment.policy
        val environment = checkNotNull(policy.identity.defaultEnvironment)
        check(environment != RuntimeEnvironment.MOCK)
        val label = if (environment == RuntimeEnvironment.TEST) "Proto 测试环境" else "生产环境"
        val reason = when (policy.endpoint(environment)) {
            EndpointStatus.Missing -> "后台地址未配置"
            EndpointStatus.Invalid -> "后台地址配置无效"
            is EndpointStatus.Configured -> "后台准入接口尚未接入"
            EndpointStatus.NotApplicable -> error("Remote environment requires an endpoint")
        }
        return object : DeviceAccessSource {
            override fun current() = DeviceAccess.OFFLINE_BLOCKED
            override val gateMessage = "$label · $reason"
        }
    }
}
