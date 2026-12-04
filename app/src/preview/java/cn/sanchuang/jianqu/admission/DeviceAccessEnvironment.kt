package cn.sanchuang.jianqu.admission

import android.content.Context
import cn.sanchuang.jianqu.environment.RuntimeEnvironment

/** Public preview stays usable; no production authorization or writable admission state. */
internal object DeviceAccessEnvironment {
    fun open(context: Context, environment: RuntimeEnvironment?): DeviceAccessSource = object : DeviceAccessSource {
        override fun current() = DeviceAccess.PREVIEW_UNENFORCED
        override fun requestRefresh(delivered: () -> Unit) = delivered()
    }
}
