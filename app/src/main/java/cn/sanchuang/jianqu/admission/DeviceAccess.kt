package cn.sanchuang.jianqu.admission

import android.app.Activity
import android.view.View
import cn.sanchuang.jianqu.device.DevicePairing

internal enum class DeviceAccess {
    CHECKING, NOT_RENTED, ACTIVE, EXPIRED, OFFLINE_BLOCKED, OFFLINE_VALID,
    // Existing public preview is not a commercial rental build. This is not a grant.
    PREVIEW_UNENFORCED;

    val allowsHome: Boolean
        get() = this == ACTIVE || this == OFFLINE_VALID || this == PREVIEW_UNENFORCED
}

internal interface DeviceAccessSource {
    val gateMessage: String? get() = null
    fun current(): DeviceAccess
    /** Nonblocking request. Publish the updated snapshot before notifying the session. */
    fun requestRefresh(delivered: () -> Unit) = delivered()
    fun close() = Unit
    fun pairing(): DevicePairing? = null
    fun checkout(): LeaseCheckout? = null
    fun developerAction(activity: Activity, changed: () -> Unit): (() -> Unit)? = null
    fun developerControl(activity: Activity, changed: () -> Unit): View? = null
}
