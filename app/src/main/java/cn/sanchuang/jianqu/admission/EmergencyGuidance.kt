package cn.sanchuang.jianqu.admission

import android.app.Activity
import android.app.AlertDialog

/** Available without business authorization or a network connection. Not an SOS service. */
internal object EmergencyGuidance {
    fun show(activity: Activity, demo: (() -> Unit)? = null) {
        val dialog = AlertDialog.Builder(activity)
            .setTitle("紧急求助")
            .setMessage("本机尚未接入真实 SOS 服务，不会发送求助消息。\n\n如遇紧急情况，请立即联系现场人员，或使用可靠的电话拨打当地紧急救助号码。")
            .setPositiveButton("知道了", null)
        if (demo != null) dialog.setNeutralButton("查看演示") { _, _ -> demo() }
        dialog.show()
    }
}
