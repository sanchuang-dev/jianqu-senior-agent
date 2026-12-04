package cn.sanchuang.jianqu.admission

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import cn.sanchuang.jianqu.device.*
import okhttp3.Call
import java.util.UUID

/** Main-thread owner of one device's rental plan, order and payment polling. */
internal class RemoteCheckout(
    context: Context,
    private val binding: DeviceBinding,
    private val client: DeviceHttpsClient,
    private val credential: DeviceCredential,
    private val onFulfilled: () -> Unit
) : LeaseCheckout {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val prefs = app.getSharedPreferences("jianqu_rental_" + binding.storageKey, Context.MODE_PRIVATE)
    private val pendingKey = "pending_order_key"
    private val activeOrderKey = "active_order_id"
    private var changed: (() -> Unit)? = null
    private var closed = false
    private var foreground = false
    private var call: Call? = null
    private var retryAt = 0L
    private var fulfilledNotified = false

    override var phase = CheckoutPhase.IDLE
        private set
    override var plans: List<RentalPlanView> = emptyList()
        private set
    override var selectedPlan: RentalPlanView? = null
        private set
    override var order: RentalOrderView? = null
        private set
    override var message: String? = null
        private set
    override var limitedWaitSeconds: Long = 0
        private set

    private val poll = object : Runnable {
        override fun run() {
            if (closed || !foreground) return
            val current = order ?: return
            if (phase == CheckoutPhase.PENDING || phase == CheckoutPhase.CONFIRMING || phase == CheckoutPhase.PAID_PENDING) {
                fetchOrder(current.orderId, quiet = true)
            }
        }
    }

    private fun now() = SystemClock.elapsedRealtime()
    private fun notifyChanged() { if (!closed) changed?.invoke() }

    private fun failureHint(reason: RentalFailure): String = when (reason) {
        RentalFailure.INPUT -> "租赁请求格式有误，请联系设备提供方。"
        RentalFailure.ENVIRONMENT -> "后台环境不一致，请联系设备提供方。"
        RentalFailure.AUTH -> "设备凭证已失效，请重新检查设备状态。"
        RentalFailure.LIMITED -> "后台请求频繁，请等待后再试。"
        RentalFailure.NETWORK -> "网络连接失败，请检查网络。"
        RentalFailure.TIMEOUT -> "请求超时，请先刷新订单状态，勿重复付款。"
        RentalFailure.TLS -> "无法验证服务器安全连接，请联系设备提供方。"
        RentalFailure.RESPONSE -> "后台响应异常，请联系设备提供方。"
        RentalFailure.SERVER -> "后台暂时不可用，请稍后重试。"
        RentalFailure.NOT_FOUND -> "订单或支付渠道不可用，请刷新后重试。"
        RentalFailure.CONFLICT -> "订单状态已变化，请刷新。"
        RentalFailure.UNAVAILABLE -> "当前环境未开放租赁服务。"
    }

    private fun limit(result: RentalResult.Failure): Boolean {
        if (result.reason != RentalFailure.LIMITED) return false
        retryAt = now() + result.retrySeconds * 1000
        limitedWaitSeconds = result.retrySeconds
        message = failureHint(result.reason)
        return true
    }

    private fun idempotencyKey(): String = prefs.getString(pendingKey, null)
        ?: UUID.randomUUID().toString().also { prefs.edit().putString(pendingKey, it).commit() }

    private fun clearKey() { prefs.edit().remove(pendingKey).apply() }

    private fun schedulePoll() {
        main.removeCallbacks(poll)
        if (!closed && foreground && order != null && (phase == CheckoutPhase.PENDING || phase == CheckoutPhase.CONFIRMING || phase == CheckoutPhase.PAID_PENDING)) {
            main.postDelayed(poll, maxOf(3_000L, retryAt - now()).coerceIn(1_000L, 60_000L))
        }
    }

    override fun load(changed: () -> Unit) {
        this.changed = changed
        if (closed) return
        if (phase == CheckoutPhase.IDLE) {
            val saved = prefs.getString(activeOrderKey, null)
            if (saved != null) {
                phase = CheckoutPhase.LOADING
                notifyChanged()
                fetchOrder(saved, quiet = false)
            } else fetchPlans()
        } else if (phase == CheckoutPhase.UNAVAILABLE) fetchPlans()
    }

    private fun fetchPlans() {
        if (now() < retryAt) { notifyChanged(); return }
        call?.cancel()
        phase = CheckoutPhase.LOADING
        message = null
        notifyChanged()
        call = client.rentalPlans(credential) { result ->
            main.post {
                if (closed) return@post
                call = null
                when (result) {
                    is RentalResult.Success -> {
                        plans = result.value
                        selectedPlan = result.value.firstOrNull()
                        phase = if (plans.isEmpty()) CheckoutPhase.UNAVAILABLE else CheckoutPhase.READY
                        message = if (plans.isEmpty()) "当前没有已上架的租赁套餐。" else null
                    }
                    is RentalResult.Failure -> {
                        limit(result)
                        phase = CheckoutPhase.UNAVAILABLE
                        if (message == null) message = failureHint(result.reason)
                    }
                }
                notifyChanged()
            }
        }
    }

    override fun choose(planId: String) {
        if (closed || (phase != CheckoutPhase.READY && phase != CheckoutPhase.FAILED && phase != CheckoutPhase.TIMED_OUT && phase != CheckoutPhase.CANCELLED && phase != CheckoutPhase.CLOSED)) return
        selectedPlan = plans.firstOrNull { it.planId == planId } ?: selectedPlan
        notifyChanged()
    }

    override fun start() {
        if (closed || phase == CheckoutPhase.CREATING || phase == CheckoutPhase.CONFIRMING) return
        if (order != null) {
            val existing = order!!
            if (existing.orderState == "open" && existing.paymentState == "pending") {
                phase = CheckoutPhase.PENDING
                refresh()
                return
            }
        }
        if (phase != CheckoutPhase.READY && phase != CheckoutPhase.FAILED && phase != CheckoutPhase.TIMED_OUT &&
            phase != CheckoutPhase.CANCELLED && phase != CheckoutPhase.CLOSED) return
        if (now() < retryAt) { message = failureHint(RentalFailure.LIMITED); notifyChanged(); return }
        val plan = selectedPlan ?: return
        phase = CheckoutPhase.CREATING
        message = null
        notifyChanged()
        call?.cancel()
        call = client.createRentalOrder(credential, plan.planId, idempotencyKey()) { result ->
            main.post {
                if (closed) return@post
                call = null
                when (result) {
                    is RentalResult.Success -> {
                        clearKey()
                        prefs.edit().putString(activeOrderKey, result.value.orderId).apply()
                        apply(result.value)
                    }
                    is RentalResult.Failure -> {
                        if (result.reason == RentalFailure.INPUT || result.reason == RentalFailure.CONFLICT ||
                            result.reason == RentalFailure.NOT_FOUND || result.reason == RentalFailure.ENVIRONMENT) clearKey()
                        limit(result)
                        phase = CheckoutPhase.FAILED
                        if (message == null) message = failureHint(result.reason)
                    }
                }
                notifyChanged()
            }
        }
    }

    override fun refresh() {
        if (closed) return
        val current = order
        if (current == null) { fetchPlans(); return }
        if (now() < retryAt) { notifyChanged(); return }
        if (phase == CheckoutPhase.PENDING) phase = CheckoutPhase.CONFIRMING
        message = null
        notifyChanged()
        fetchOrder(current.orderId, quiet = false)
    }

    private fun fetchOrder(orderId: String, quiet: Boolean) {
        call?.cancel()
        call = client.rentalOrder(credential, orderId) { result ->
            main.post {
                if (closed) return@post
                call = null
                when (result) {
                    is RentalResult.Success -> apply(result.value)
                    is RentalResult.Failure -> {
                        if (!quiet) {
                            limit(result)
                            if (message == null) message = failureHint(result.reason)
                            if (order == null) phase = CheckoutPhase.UNAVAILABLE
                        }
                    }
                }
                notifyChanged()
            }
        }
    }

    override fun cancel() {
        if (closed) return
        val current = order ?: return
        if (current.orderState != "open" || current.paymentState == "paid") return
        phase = CheckoutPhase.CONFIRMING
        message = null
        notifyChanged()
        call?.cancel()
        call = client.cancelRentalOrder(credential, current.orderId) { result ->
            main.post {
                if (closed) return@post
                call = null
                when (result) {
                    is RentalResult.Success -> { clearKey(); apply(result.value) }
                    is RentalResult.Failure -> {
                        limit(result)
                        phase = CheckoutPhase.PENDING
                        if (message == null) message = failureHint(result.reason)
                    }
                }
                notifyChanged()
            }
        }
    }

    override fun simulate(): Boolean {
        if (closed || phase != CheckoutPhase.PENDING) return false
        val payment = order?.payment ?: return false
        if (!payment.simulated || payment.state != "pending") return false
        phase = CheckoutPhase.CONFIRMING
        message = "正在请求 TEST 模拟支付渠道确认，请勿重复付款。"
        notifyChanged()
        call?.cancel()
        call = client.simulatePayment(credential, payment.intentId) { result ->
            main.post {
                if (closed) return@post
                call = null
                when (result) {
                    is RentalResult.Success -> apply(result.value)
                    is RentalResult.Failure -> {
                        limit(result)
                        if (phase != CheckoutPhase.PAYMENT_EXCEPTION && phase != CheckoutPhase.FULFILLED) {
                            phase = CheckoutPhase.PENDING
                            if (message == null) message = "支付确认结果不明，请刷新订单状态，勿重复付款。"
                        }
                    }
                }
                notifyChanged()
            }
        }
        return true
    }

    private fun apply(value: RentalOrderView) {
        order = value
        if (value.orderState == "cancelled" || value.fulfillmentState == "fulfilled" && value.orderState == "closed" || value.orderState == "closed" && value.paymentState == "pending") {
            prefs.edit().remove(activeOrderKey).apply()
        } else {
            prefs.edit().putString(activeOrderKey, value.orderId).apply()
        }
        message = null
        phase = when {
            value.fulfillmentState == "fulfilled" -> CheckoutPhase.FULFILLED
            value.paymentState == "paid" && value.fulfillmentState == "failed" -> CheckoutPhase.PAYMENT_EXCEPTION
            value.orderState == "cancelled" -> CheckoutPhase.CANCELLED
            value.orderState == "closed" && value.paymentState == "paid" -> CheckoutPhase.PAYMENT_EXCEPTION
            value.orderState == "closed" -> CheckoutPhase.CLOSED
            value.paymentState == "paid" -> CheckoutPhase.PAID_PENDING
            else -> CheckoutPhase.PENDING
        }
        if (phase == CheckoutPhase.FULFILLED && !fulfilledNotified) {
            fulfilledNotified = true
            clearKey()
            onFulfilled()
        }
        schedulePoll()
    }

    override fun foreground() {
        foreground = true
        schedulePoll()
    }

    override fun background() {
        foreground = false
        main.removeCallbacks(poll)
    }

    fun close() {
        closed = true
        background()
        call?.cancel()
        call = null
        changed = null
    }
}
