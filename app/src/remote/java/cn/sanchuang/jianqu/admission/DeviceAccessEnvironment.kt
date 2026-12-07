package cn.sanchuang.jianqu.admission

import android.content.Context
import cn.sanchuang.jianqu.environment.RuntimeEnvironment

internal object DeviceAccessEnvironment {
    fun open(context: Context, environment: RuntimeEnvironment?): DeviceAccessSource =
        remoteDeviceAccess(context, checkNotNull(environment))
}
