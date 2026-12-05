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
    private val prefs = app.getSharedPreferences("jianqu_rental_" + binding.storageKey + "_" + credential.deviceId, Context.MODE_PRIVATE)
    private val journal = RentalOrderJournal(
        read = { prefs.getString("order_journal_v1", null) },
        write = { value -> prefs.edit().putString("order_journal_v1", value).commit() }
    )
    private var storageFailed = false
    private var requestEpoch = 0L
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
            if (!usable()) return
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

    private fun persist(operation: () -> Boolean): Boolean = try { operation() } catch (_: RuntimeException) { false }
    private fun usable() = !closed && foreground && !storageFailed && call == null
    private fun storageFailure() {
        storageFailed = true
        phase = CheckoutPhase.UNAVAILABLE
        message = "无法安全保存订单恢复信息，请联系设备提供方。不要重复下单或付款。"
        notifyChanged()
    }
    private fun saved(): RentalOrderJournal.Entry? {
        return try { journal.current() } catch (_: RuntimeException) { storageFailure(); null }
    }
    private fun invalidateRequest() {
        requestEpoch++
        val old = call
        call = null
        old?.cancel()
    }
    private fun accepted(epoch: Long): Boolean = !closed && foreground && epoch == requestEpoch
    private fun recover(entry: RentalOrderJournal.Pending) {
        if (!usable() || now() < retryAt) return
        create(entry)
    }

    private fun schedulePoll() {
        main.removeCallbacks(poll)
        if (!closed && foreground && order != null && (phase == CheckoutPhase.PENDING || phase == CheckoutPhase.CONFIRMING || phase == CheckoutPhase.PAID_PENDING)) {
            main.postDelayed(poll, maxOf(3_000L, retryAt - now()).coerceIn(1_000L, 60_000L))
        }
    }

    override fun observe(changed: () -> Unit) { this.changed = changed }

    override fun load(changed: () -> Unit) {
        observe(changed)
        if (!usable() || now() < retryAt) return
        val entry = saved()
        if (storageFailed) return
        when (entry) {
            is RentalOrderJournal.Active -> {
                phase = CheckoutPhase.LOADING
                notifyChanged()
                fetchOrder(entry.orderId, quiet = false)
            }
            is RentalOrderJournal.Pending -> {
                // First render never replays a write. Explicit recovery uses exactly the saved plan/key.
                if (phase == CheckoutPhase.IDLE) {
                    phase = CheckoutPhase.UNAVAILABLE
                    message = "上次下单结果待确认。重新加载将恢复原订单，不创建新的付款请求。"
                    notifyChanged()
                } else if (phase == CheckoutPhase.UNAVAILABLE) recover(entry)
            }
            null -> if (phase == CheckoutPhase.IDLE || phase == CheckoutPhase.UNAVAILABLE) fetchPlans()
        }
    }

    private fun fetchPlans() {
        if (!usable() || now() < retryAt) { notifyChanged(); return }
        val epoch = ++requestEpoch
        phase = CheckoutPhase.LOADING
        message = null
        notifyChanged()
        call = client.rentalPlans(credential) { result ->
            main.post {
                if (!accepted(epoch)) return@post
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
        if (!usable() || saved() != null || storageFailed || (phase != CheckoutPhase.READY && phase != CheckoutPhase.FAILED && phase != CheckoutPhase.TIMED_OUT && phase != CheckoutPhase.CANCELLED && phase != CheckoutPhase.CLOSED)) return
        selectedPlan = plans.firstOrNull { it.planId == planId } ?: selectedPlan
        notifyChanged()
    }

    override fun start() {
        if (!usable() || phase == CheckoutPhase.CREATING || phase == CheckoutPhase.CONFIRMING) return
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
        val existing = saved()
        if (storageFailed) return
        if (existing is RentalOrderJournal.Active) {
            fetchOrder(existing.orderId, quiet = false)
            return
        }
        val plan = selectedPlan ?: return
        val entry = existing as? RentalOrderJournal.Pending ?: RentalOrderJournal.Pending(plan.planId, UUID.randomUUID().toString())
        if (entry.planId != plan.planId) {
            phase = CheckoutPhase.UNAVAILABLE
            message = "存在待确认的原订单，请先重新加载恢复。"
            notifyChanged()
            return
        }
        if (existing == null && !persist { journal.begin(entry) }) { storageFailure(); return }
        create(entry)
    }

    private fun create(entry: RentalOrderJournal.Pending) {
        if (!usable() || now() < retryAt) return
        val epoch = ++requestEpoch
        fulfilledNotified = false
        order = null
        phase = CheckoutPhase.CREATING
        message = null
        notifyChanged()
        call = client.createRentalOrder(credential, entry.planId, entry.key) { result ->
            main.post {
                if (!accepted(epoch)) return@post
                call = null
                when (result) {
                    is RentalResult.Success -> {
                        apply(result.value)
                    }
                    is RentalResult.Failure -> {
                        // A later rejection cannot establish that an earlier timed-out write did not commit.
                        limit(result)
                        phase = CheckoutPhase.UNAVAILABLE
                        if (message == null) message = failureHint(result.reason) + " 原订单结果待确认，请重新加载恢复。"
                    }
                }
                notifyChanged()
            }
        }
    }

    override fun refresh() {
        if (!usable()) return
        val entry = saved()
        if (storageFailed) return
        val current = order
        if (current == null || entry is RentalOrderJournal.Pending) {
            when (entry) {
                is RentalOrderJournal.Active -> fetchOrder(entry.orderId, quiet = false)
                is RentalOrderJournal.Pending -> recover(entry)
                null -> if (!storageFailed) fetchPlans()
            }
            return
        }
        if (now() < retryAt) { notifyChanged(); return }
        if (phase == CheckoutPhase.PENDING) phase = CheckoutPhase.CONFIRMING
        message = null
        notifyChanged()
        fetchOrder(current.orderId, quiet = false)
    }

    private fun hideNativeCode() {
        val current = order ?: return
        val payment = current.payment ?: return
        if (!payment.simulated && payment.codeUrl != null) order = current.copy(payment = payment.copy(codeUrl = null))
    }

    private fun fetchOrder(orderId: String, quiet: Boolean) {
        if (!usable() || now() < retryAt) { schedulePoll(); return }
        val epoch = ++requestEpoch
        call = client.rentalOrder(credential, orderId) { result ->
            main.post {
                if (!accepted(epoch)) return@post
                call = null
                when (result) {
                    is RentalResult.Success -> apply(result.value)
                    is RentalResult.Failure -> {
                        hideNativeCode()
                        limit(result)
                        if (!quiet || result.reason == RentalFailure.LIMITED) message = failureHint(result.reason)
                        if (order == null) phase = CheckoutPhase.UNAVAILABLE
                        else if (phase == CheckoutPhase.CONFIRMING) phase = if (order?.paymentState == "paid") CheckoutPhase.PAID_PENDING else CheckoutPhase.PENDING
                        schedulePoll()
                    }
                }
                notifyChanged()
            }
        }
    }

    override fun cancel() {
        if (!usable() || now() < retryAt || phase != CheckoutPhase.PENDING) return
        val current = order ?: return
        if (current.orderState != "open" || current.paymentState == "paid") return
        hideNativeCode()
        phase = CheckoutPhase.CONFIRMING
        message = null
        notifyChanged()
        val epoch = ++requestEpoch
        call = client.cancelRentalOrder(credential, current.orderId) { result ->
            main.post {
                if (!accepted(epoch)) return@post
                call = null
                when (result) {
                    is RentalResult.Success -> apply(result.value)
                    is RentalResult.Failure -> {
                        limit(result)
                        phase = CheckoutPhase.PENDING
                        if (message == null) message = failureHint(result.reason)
                        schedulePoll()
                    }
                }
                notifyChanged()
            }
        }
    }

    override fun simulate(): Boolean {
        if (!usable() || now() < retryAt || phase != CheckoutPhase.PENDING ||
            binding.environment != cn.sanchuang.jianqu.environment.RuntimeEnvironment.TEST) return false
        val payment = order?.payment ?: return false
        if (!payment.simulated || payment.state != "pending") return false
        phase = CheckoutPhase.CONFIRMING
        message = "正在请求 TEST 模拟支付渠道确认，请勿重复付款。"
        notifyChanged()
        val epoch = ++requestEpoch
        call = client.simulatePayment(credential, payment.intentId) { result ->
            main.post {
                if (!accepted(epoch)) return@post
                call = null
                when (result) {
                    is RentalResult.Success -> apply(result.value)
                    is RentalResult.Failure -> {
                        limit(result)
                        if (phase != CheckoutPhase.PAYMENT_EXCEPTION && phase != CheckoutPhase.FULFILLED) {
                            phase = CheckoutPhase.PENDING
                            if (message == null) message = "支付确认结果不明，请刷新订单状态，勿重复付款。"
                        }
                        schedulePoll()
                    }
                }
                notifyChanged()
            }
        }
        return true
    }

    private fun apply(value: RentalOrderView) {
        val terminal = value.paymentState == "pending" && (value.orderState == "cancelled" || value.orderState == "closed") ||
            value.fulfillmentState == "fulfilled" && value.orderState == "closed"
        val previous = saved()
        if (storageFailed) return
        if (!(terminal && previous == null && order?.orderId == value.orderId) &&
            !persist { journal.accept(value.orderId, terminal) }) { storageFailure(); return }
        order = value
        limitedWaitSeconds = 0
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
            onFulfilled()
        }
        schedulePoll()
    }

    override fun foreground() {
        if (closed || foreground) return
        foreground = true
        if (phase != CheckoutPhase.IDLE && !storageFailed) {
            when (val entry = saved()) {
                is RentalOrderJournal.Active -> fetchOrder(entry.orderId, quiet = false)
                is RentalOrderJournal.Pending -> {
                    phase = CheckoutPhase.UNAVAILABLE
                    message = "上次下单结果待确认，请重新加载恢复。"
                }
                null -> if (phase == CheckoutPhase.LOADING) phase = CheckoutPhase.IDLE
            }
        }
        schedulePoll()
    }

    override fun background() {
        foreground = false
        hideNativeCode()
        main.removeCallbacks(poll)
        invalidateRequest()
        changed = null
    }

    fun close() {
        closed = true
        background()
        call?.cancel()
        call = null
        changed = null
    }
}
