package cn.sanchuang.jianqu.admission

import cn.sanchuang.jianqu.JianquDimensions

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.view.Gravity
import android.view.View
import cn.sanchuang.jianqu.environment.EnvironmentSession
import cn.sanchuang.jianqu.environment.RuntimeEnvironment
import cn.sanchuang.jianqu.JianquColors
import cn.sanchuang.jianqu.JianquDrawables
import cn.sanchuang.jianqu.JianquTypography

internal object DeviceAccessEnvironment {
    fun open(context: Context, environment: RuntimeEnvironment?): DeviceAccessSource {
        val target = checkNotNull(environment)
        val source = if (target == RuntimeEnvironment.MOCK) LocalDeviceAccess(context.applicationContext)
            else remoteDeviceAccess(context, target)
        return object : DeviceAccessSource by source {
            override fun developerAction(activity: Activity, changed: () -> Unit): () -> Unit = {
                val session = EnvironmentSession.get(activity)
                val epoch = session.generation
                if (session.services === this) {
                    val options = if (target == RuntimeEnvironment.MOCK)
                        arrayOf("运行环境", "设备租赁开发场景") else arrayOf("运行环境")
                    AlertDialog.Builder(activity)
                        .setTitle("开发调试 · " + target.name)
                        .setItems(options) { _, index ->
                            if (session.generation == epoch) {
                                if (index == 0) chooseEnvironment(activity, session, changed)
                                else source.developerAction(activity, changed)?.invoke()
                            }
                        }.setNegativeButton("取消", null).show()
                }
            }

            override fun developerControl(activity: Activity, changed: () -> Unit): View {
                val ui = JianquColors(activity)
                return JianquTypography.text(activity, "开发调试", JianquTypography.supportingSp, ui.accentStrong, true).apply {
                    gravity = Gravity.CENTER
                    contentDescription = "运行环境与开发调试"
                    setOnClickListener { developerAction(activity, changed).invoke() }
                    isFocusable = true
                }
            }
        }
    }

    private fun chooseEnvironment(activity: Activity, session: EnvironmentSession, changed: () -> Unit) {
        val epoch = session.generation
        fun apply(target: RuntimeEnvironment) {
            if (session.generation != epoch) return
            val before = session.generation
            val reason = session.switch(target)
            if (reason != null) AlertDialog.Builder(activity).setMessage(reason)
                .setPositiveButton("知道了", null).show()
            else if (session.generation != before) changed()
        }
        val options = RuntimeEnvironment.entries
        AlertDialog.Builder(activity).setTitle("运行环境")
            .setSingleChoiceItems(arrayOf("MOCK · 本地模拟", "TEST · Proto 测试", "PROD · 生产"),
                options.indexOf(session.environment)) { dialog, index ->
                dialog.dismiss()
                val target = options[index]
                if (target == RuntimeEnvironment.PROD && target != session.environment)
                    AlertDialog.Builder(activity).setTitle("切换生产环境")
                        .setMessage("生产环境涉及真实业务数据。请确认具备访问授权；租赁及真实付款尚未接入。")
                        .setNegativeButton("取消", null).setPositiveButton("确认切换") { _, _ -> apply(target) }.show()
                else apply(target)
            }.setNegativeButton("取消", null).show()
    }
}

/** Only compiled into the separately identified localDevelopment APK. Never reads legacy rental prefs. */
private class LocalDeviceAccess(context: Context) : DeviceAccessSource {
    private val preferences = context.getSharedPreferences("local_admission_scenarios", Context.MODE_PRIVATE)
    private val scenarios = listOf(
        DeviceAccess.NOT_RENTED to "尚未租赁",
        DeviceAccess.ACTIVE to "租赁有效",
        DeviceAccess.EXPIRED to "租赁已到期",
        DeviceAccess.OFFLINE_BLOCKED to "离线 · 无有效凭证",
        DeviceAccess.OFFLINE_VALID to "离线 · 有效凭证（模拟）",
        DeviceAccess.CHECKING to "检查中（模拟）"
    )
    private var state = scenarios.firstOrNull {
        it.first.name == preferences.getString("scenario", null)
    }?.first ?: DeviceAccess.NOT_RENTED
    private var closed = false
    override fun current(): DeviceAccess = if (closed) DeviceAccess.OFFLINE_BLOCKED else state
    override fun requestRefresh(delivered: () -> Unit) = delivered()
    override fun close() {
        closed = true
        localCheckout.close()
    }

    private val localCheckout = LocalCheckout { select(DeviceAccess.ACTIVE, resetCheckout = false) }
    override fun checkout(): LeaseCheckout = localCheckout

    private fun select(state: DeviceAccess, resetCheckout: Boolean = true) {
        if (closed) return
        this.state = state
        preferences.edit().putString("scenario", state.name).apply()
        if (resetCheckout) localCheckout.reset()
    }

    override fun developerAction(activity: Activity, changed: () -> Unit): () -> Unit = {
        AlertDialog.Builder(activity)
            .setTitle("设备租赁 · 开发场景")
            .setSingleChoiceItems(scenarios.map { it.second }.toTypedArray(),
                scenarios.indexOfFirst { it.first == current() }) { dialog, index ->
                select(scenarios[index].first)
                dialog.dismiss()
                changed()
            }
            .setNegativeButton("取消", null)
            .show()
    }


}

/** Fake order service, restricted to the localDevelopment source set. */
private class LocalCheckout(private val confirmed: () -> Unit) : LeaseCheckout {
    override var term = LeaseTerm.MONTH
        private set
    override var phase = CheckoutPhase.IDLE
        private set

    private var closed = false
    fun close() { closed = true; reset() }

    fun reset() {
        term = LeaseTerm.MONTH
        phase = CheckoutPhase.IDLE
    }
    override fun choose(term: LeaseTerm) {
        if (!closed && phase != CheckoutPhase.PENDING && phase != CheckoutPhase.CONFIRMED) this.term = term
    }
    override fun start() { if (!closed) phase = phase.transition(CheckoutEvent.START) }
    override fun cancel() { if (!closed) phase = phase.transition(CheckoutEvent.CANCEL) }
    override fun recheck() { if (!closed) phase = phase.transition(CheckoutEvent.RECHECK) }

    override fun developmentActions(activity: Activity, changed: () -> Unit): View? {
        if (closed || phase != CheckoutPhase.PENDING) return null
        val ui = JianquColors(activity)
        return JianquTypography.text(activity, "模拟付款结果", JianquTypography.bodySp, ui.accentStrong, true).apply {
            gravity = Gravity.CENTER
            minHeight = (JianquDimensions.largeActionHeightDp * resources.displayMetrics.density + .5f).toInt()
            background = JianquDrawables.touch(activity, ui.accentSoft, stroke = ui.accentSoftBorder)
            setOnClickListener {
                AlertDialog.Builder(activity)
                    .setTitle("开发测试 · 不产生真实付款")
                    .setItems(arrayOf("模拟服务端确认成功", "模拟付款失败", "模拟订单超时")) { _, index ->
                        val event = listOf(CheckoutEvent.CONFIRM, CheckoutEvent.FAIL, CheckoutEvent.TIMEOUT)[index]
                        if (closed) return@setItems
                        phase = phase.transition(event)
                        if (phase == CheckoutPhase.CONFIRMED) confirmed()
                        changed()
                    }.setNegativeButton("取消", null).show()
            }
            isFocusable = true
        }
    }
}
