package cn.sanchuang.jianqu.admission

/**
 * Server-owned rental facts. RENT-01 has no production price policy; plans carry
 * [testOnly] and a simulated payment channel so the UI can never imply real money.
 */
internal data class RentalPlanView(
    val planId: String,
    val code: String,
    val name: String,
    val termMonths: Int,
    val amountCents: Long,
    val testOnly: Boolean
)

internal data class RentalPaymentView(
    val intentId: String,
    val simulated: Boolean,
    val state: String,
    val expiresAt: Long,
    val codeUrl: String? = null,
    val providerState: String? = null
)

internal data class RentalLeaseView(val startsAt: Long, val endsAt: Long)

internal data class RentalOrderView(
    val orderId: String,
    val orderState: String,
    val paymentState: String,
    val fulfillmentState: String,
    val planName: String,
    val termMonths: Int,
    val amountCents: Long,
    val expiresAt: Long,
    val deviceAssetCode: String,
    val deviceDisplayName: String,
    val payment: RentalPaymentView?,
    val lease: RentalLeaseView?
)

internal enum class CheckoutPhase {
    IDLE, LOADING, UNAVAILABLE, READY, CREATING, PENDING, CONFIRMING, PAID_PENDING,
    FULFILLED, PAYMENT_EXCEPTION, FAILED, TIMED_OUT, CANCELLED, CLOSED
}

internal val CheckoutPhase.busy: Boolean
    get() = this == CheckoutPhase.CREATING || this == CheckoutPhase.CONFIRMING

internal val CheckoutPhase.finished: Boolean
    get() = this == CheckoutPhase.FULFILLED || this == CheckoutPhase.PAYMENT_EXCEPTION

/**
 * Presentation-only checkout. It never grants access; only a fresh server
 * admission snapshot can do that.
 */
internal interface LeaseCheckout {
    val phase: CheckoutPhase
    val plans: List<RentalPlanView>
    val selectedPlan: RentalPlanView?
    val order: RentalOrderView?
    val message: String?
    val limitedWaitSeconds: Long get() = 0

    /** Attach the visible renderer and load plans at most once per gate visit. */
    fun observe(changed: () -> Unit) = Unit
    fun load(changed: () -> Unit)
    fun choose(planId: String)
    fun start()
    fun refresh()
    fun cancel()
    /** Explicit TEST provider simulation; never a client assertion of payment. */
    fun simulate(): Boolean
    fun foreground() = Unit
    fun background() = Unit
}
