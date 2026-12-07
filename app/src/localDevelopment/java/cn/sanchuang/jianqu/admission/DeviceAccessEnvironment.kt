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
    private val plan = RentalPlanView("local-test-month", "LOCAL-TEST", "本地模拟月租", 1, 18000, true)
    private var changed: (() -> Unit)? = null
    private var closed = false
    private var startedAt = 0L
    override var phase = CheckoutPhase.IDLE
        private set
    override var plans: List<RentalPlanView> = listOf(plan)
        private set
    override var selectedPlan: RentalPlanView? = plan
        private set
    override var order: RentalOrderView? = null
        private set
    override var message: String? = null
        private set

    fun close() { closed = true; reset() }
    fun reset() {
        phase = CheckoutPhase.IDLE
        order = null
        startedAt = 0
        message = null
    }
    override fun load(changed: () -> Unit) {
        this.changed = changed
        if (!closed && phase == CheckoutPhase.IDLE) phase = CheckoutPhase.READY
    }
    override fun choose(planId: String) {
        if (!closed && phase == CheckoutPhase.READY) selectedPlan = plans.firstOrNull { it.planId == planId } ?: selectedPlan
    }
    override fun start() {
        if (closed || phase != CheckoutPhase.READY && phase != CheckoutPhase.FAILED && phase != CheckoutPhase.TIMED_OUT && phase != CheckoutPhase.CANCELLED && phase != CheckoutPhase.CLOSED) return
        val now = System.currentTimeMillis()
        startedAt = now
        order = RentalOrderView(
            orderId = "00000000-0000-4000-8000-000000000101",
            orderState = "open", paymentState = "pending", fulfillmentState = "pending",
            planName = plan.name, termMonths = plan.termMonths, amountCents = plan.amountCents,
            expiresAt = now + 15 * 60_000L, deviceAssetCode = "JQ-DEV-LOCAL",
            deviceDisplayName = "本地模拟设备",
            payment = RentalPaymentView("00000000-0000-4000-8000-000000000102", true, "pending", now + 15 * 60_000L),
            lease = null
        )
        phase = CheckoutPhase.PENDING
        message = null
        changed?.invoke()
    }
    override fun refresh() {
        if (!closed) changed?.invoke()
    }
    override fun cancel() {
        if (closed) return
        val current = order ?: return
        if (current.orderState != "open" || current.paymentState == "paid") return
        order = current.copy(orderState = "cancelled", payment = current.payment?.copy(state = "cancelled"))
        phase = CheckoutPhase.CANCELLED
        changed?.invoke()
    }
    override fun simulate(): Boolean {
        if (closed || phase != CheckoutPhase.PENDING) return false
        val current = order ?: return false
        val now = System.currentTimeMillis()
        order = current.copy(
            orderState = "closed", paymentState = "paid", fulfillmentState = "fulfilled",
            payment = current.payment?.copy(state = "succeeded"),
            lease = RentalLeaseView(startedAt, startedAt + 30 * 24 * 60 * 60 * 1000L)
        )
        phase = CheckoutPhase.FULFILLED
        message = null
        changed?.invoke()
        confirmed()
        return true
    }
}
