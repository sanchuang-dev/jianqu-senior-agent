package cn.sanchuang.jianqu.admission

import cn.sanchuang.jianqu.JianquSpacing

import android.app.Activity
import android.app.AlertDialog
import android.text.InputFilter
import android.text.InputType
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import cn.sanchuang.jianqu.device.PairingCode
import cn.sanchuang.jianqu.device.PairingPresentation
import cn.sanchuang.jianqu.device.PairingState
import cn.sanchuang.jianqu.environment.RuntimeEnvironment
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import cn.sanchuang.jianqu.JianquGlassMaterial
import cn.sanchuang.jianqu.JianquColors
import cn.sanchuang.jianqu.JianquIcons
import cn.sanchuang.jianqu.R
import cn.sanchuang.jianqu.JianquDrawables
import cn.sanchuang.jianqu.JianquTypography
import cn.sanchuang.jianqu.JianquDimensions
import cn.sanchuang.jianqu.LauncherSystemBars

/** The active business environment, not checkout availability, owns the notice. */
internal fun rentalEnvironmentNotice(environment: RuntimeEnvironment?): String? = when (environment) {
    RuntimeEnvironment.MOCK -> "本地开发 · 所有订单与授权均为模拟"
    RuntimeEnvironment.TEST -> "TEST · 订单与租约由服务端记录，模拟支付不产生真实扣款"
    else -> null
}

/** Standalone gate. It never grants access or writes a rental entitlement. */
internal class LeaseGateView(private val activity: Activity) {
    private val ui = JianquColors(activity)
    private fun dp(n: Int) = (activity.resources.displayMetrics.density * n + .5f).toInt()
    private val wide get() = activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE &&
        activity.resources.configuration.screenWidthDp >= 660

    private fun column() = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    private fun row() = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private fun add(parent: LinearLayout, view: View, top: Int = 0) {
        parent.addView(view, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(top) })
    }
    private fun copy(parent: LinearLayout, value: String, size: Float, color: Int = ui.ink,
                     top: Int = 0, display: Boolean = false, bold: Boolean = false): TextView {
        val view = if (display) JianquTypography.display(activity, value, size, color)
            else JianquTypography.text(activity, value, size, color, bold)
        add(parent, view, top)
        return view
    }
    private fun button(title: String, primary: Boolean, run: () -> Unit): TextView =
        JianquTypography.text(activity, title, JianquTypography.bodyEmphasisSp, if (primary) ui.onAccent else ui.ink, true).apply {
            gravity = Gravity.CENTER
            minHeight = dp(if (primary) JianquDimensions.largeActionHeightDp else JianquDimensions.compactActionHeightDp)
            setPadding(dp(JianquSpacing.space10Dp), dp(JianquSpacing.space8Dp), dp(JianquSpacing.space10Dp), dp(JianquSpacing.space8Dp))
            background = JianquDrawables.touch(activity, if (primary) ui.accentStrong else ui.surface,
                stroke = if (primary) null else ui.border)
            setOnClickListener { run() }
            isFocusable = true
        }
    private fun action(parent: LinearLayout, title: String, primary: Boolean = false, top: Int = 10, run: () -> Unit) =
        add(parent, button(title, primary, run), top)

    private fun welcome(state: DeviceAccess, pending: Boolean, checkoutAvailable: Boolean, environment: RuntimeEnvironment?, environmentLabel: String?, pairing: PairingPresentation?): LinearLayout {
        val pane = column().apply {
            gravity = if (wide) Gravity.CENTER_VERTICAL else Gravity.CENTER_HORIZONTAL
            setPadding(dp(if (wide) 22 else 8), dp(8), dp(if (wide) 24 else 8), dp(8))
        }
        fun intro(value: String, size: Float, color: Int = ui.ink, top: Int = 0, display: Boolean = false, bold: Boolean = false) =
            copy(pane, value, size, color, top, display, bold).apply {
                gravity = if (wide) Gravity.START else Gravity.CENTER
            }
        intro("见趣 · 闺蜜机", JianquTypography.bodyLargeSp, bold = true)
        val headline = if (pairing != null) "设备配对" else when (state) {
            DeviceAccess.NOT_RENTED -> if (pending) "即将开启新生活" else "美好生活，\n从见趣开始"
            DeviceAccess.EXPIRED -> "期待继续陪伴您"
            DeviceAccess.OFFLINE_BLOCKED -> "暂时无法验证租赁状态"
            else -> "正在检查设备状态"
        }
        intro(if (!wide) headline.replace("\n", "") else headline, if (wide) JianquTypography.displayLargeSp else JianquTypography.displayCompactSp,
            top = if (wide) 28 else 16, display = true)
        intro(if (pairing != null) "由设备提供方完成注册，租赁资格需另行验证。" else when (state) {
            DeviceAccess.NOT_RENTED -> if (checkoutAvailable) "开通本机租赁，即可使用见趣桌面。" else "本机尚未租赁，请联系设备提供方。"
            DeviceAccess.EXPIRED -> "设备租赁已到期，续租后即可恢复使用。"
            DeviceAccess.OFFLINE_BLOCKED -> "暂不能进入桌面，请根据下方提示操作。"
            else -> "请稍后重新检查设备状态。"
        }, JianquTypography.bodySp, ui.muted, 12)
        environmentLabel?.let { intro(it, JianquTypography.captionLargeSp, ui.muted, 16) }
        rentalEnvironmentNotice(environment)?.let { intro(it, JianquTypography.captionLargeSp, ui.muted, 8) }
        return pane
    }

    fun render(state: DeviceAccess, developer: View?, checkout: LeaseCheckout?, environment: RuntimeEnvironment?,
               retry: () -> Unit, network: () -> Unit, changed: () -> Unit, gateMessage: String? = null, environmentLabel: String? = null,
               pairing: PairingPresentation? = null, submitPairing: (String) -> Boolean = { false },
               confirmPairingReset: () -> Unit = {}): View {
        val root = FrameLayout(activity).apply { setBackgroundColor(ui.background) }
        root.addView(ImageView(activity).apply {
            setImageResource(R.drawable.jq_daylight_background)
            scaleType = ImageView.ScaleType.CENTER_CROP
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, FrameLayout.LayoutParams(-1, -1))
        root.addView(View(activity).apply {
            setBackgroundColor(activity.getColor(R.color.jq_lease_scrim))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, FrameLayout.LayoutParams(-1, -1))
        val scroll = ScrollView(activity).apply { isFillViewport = true }
        root.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        val frame = FrameLayout(activity).apply { setPadding(dp(JianquSpacing.space20Dp), dp(JianquSpacing.space14Dp), dp(JianquSpacing.space20Dp), dp(JianquSpacing.space14Dp)) }
        scroll.addView(frame)
        val shell = column()
        frame.addView(shell, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        LauncherSystemBars.insetContent(scroll)
        // The measured viewport excludes the navigation bar even when it is on the side.
        frame.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val available = (frame.width - frame.paddingLeft - frame.paddingRight).coerceAtLeast(1)
            val width = available.coerceAtMost(dp(if (wide) 1040 else 520))
            if (shell.layoutParams.width != width) {
                shell.layoutParams = shell.layoutParams.apply { this.width = width }
            }
        }
        val rentalPage = state == DeviceAccess.NOT_RENTED || state == DeviceAccess.EXPIRED
        val pending = rentalPage && checkout?.phase in setOf(CheckoutPhase.PENDING, CheckoutPhase.CONFIRMING, CheckoutPhase.PAID_PENDING, CheckoutPhase.FULFILLED)
        val intro = welcome(state, pending, checkout != null, environment, environmentLabel, pairing)
        val card = column().apply {
            val padding = dp(if (wide) 18 else 20)
            setPadding(padding, padding, padding, padding)
        }
        card.background = JianquGlassMaterial.PANEL.background(root, card, R.drawable.jq_daylight_background,
            JianquDimensions.companionRadiusDp, activity.getColor(R.color.jq_lease_scrim))
        scroll.setOnScrollChangeListener { _, _, _, _, _ -> card.invalidate() }
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> card.invalidate() }

        if (pairing != null) {
            pairingCard(card, pairing, submitPairing, confirmPairingReset)
        } else if (rentalPage && checkout != null) {
            checkout.observe(changed)
            if (checkout.phase == CheckoutPhase.IDLE) checkout.load(changed)
            rental(card, checkout, state, changed, retry)
        } else {
            copy(card, if (gateMessage != null) "设备状态验证" else if (state == DeviceAccess.OFFLINE_BLOCKED) "连接网络后重试" else "设备状态验证",
                JianquTypography.sectionSp, display = true)
            copy(card, gateMessage ?: "暂时不能进入桌面。", JianquTypography.bodySp, ui.muted, 12)
            action(card, "重新检查", true, 20, retry)
        }

        // Secondary actions belong with the welcome copy, not in a full-width button bar.
        val utilities = row().apply { gravity = if (wide) Gravity.START else Gravity.CENTER }
        fun utility(icon: Int, title: String, description: String, click: () -> Unit) =
            JianquIcons.label(activity, icon, title, JianquTypography.bodyCompactSp, ui.ink, bold = false).apply {
                minimumHeight = dp(JianquDimensions.compactActionHeightDp)
                setPadding(dp(JianquSpacing.space8Dp), 0, dp(JianquSpacing.space8Dp), 0)
                background = utilityFeedback()
                contentDescription = description
                setOnClickListener { click() }
                isFocusable = true
            }
        fun addUtility(view: View) {
            utilities.addView(view, LinearLayout.LayoutParams(-2, dp(JianquDimensions.compactActionHeightDp)).apply {
                if (utilities.childCount > 0) leftMargin = dp(JianquSpacing.space12Dp)
            })
        }
        addUtility(utility(R.drawable.ic_jq_network, "网络", "网络设置", network))
        addUtility(utility(R.drawable.ic_jq_support, "客服", "查看客服信息") { showSupport() })
        developer?.let {
            it.background = utilityFeedback()
            if (it is TextView) {
                it.text = "调试"
                it.textSize = JianquTypography.bodyCompactSp
                JianquTypography.applyWeight(it, false)
                it.setTextColor(ui.ink)
                val icon = activity.getDrawable(R.drawable.ic_jq_development)?.mutate()
                icon?.setTint(ui.ink)
                it.setCompoundDrawablesWithIntrinsicBounds(icon, null, null, null)
                it.compoundDrawablePadding = dp(JianquDimensions.utilityIconGapDp)
                it.gravity = Gravity.CENTER
                it.setPadding(dp(JianquSpacing.space8Dp), 0, dp(JianquSpacing.space8Dp), 0)
            }
            addUtility(it)
        }
        add(intro, utilities, 18)
        // Never make access to emergency guidance conditional on rental or network.
        action(intro, "紧急求助指引", false, 8) { EmergencyGuidance.show(activity) }

        if (wide) {
            val content = row()
            content.addView(intro, LinearLayout.LayoutParams(0, -2, 0.95f))
            content.addView(card, LinearLayout.LayoutParams(0, -2, 1.05f).apply { leftMargin = dp(22) })
            add(shell, content)
        } else {
            add(shell, intro)
            add(shell, card, 12)
        }
        return root
    }

    private fun pairingCard(card: LinearLayout, pairing: PairingPresentation,
                            submit: (String) -> Boolean, reset: () -> Unit) {
        val title = when (pairing.state) {
            PairingState.UNREGISTERED -> "本机尚未配对"
            PairingState.SUBMITTING -> "正在提交配对"
            PairingState.UNCERTAIN -> "配对结果待确认"
            PairingState.CREDENTIAL_PRESENT -> "设备凭证已保存"
            PairingState.AUTH_REQUIRED -> "设备凭证已失效"
            PairingState.DEVICE_DISABLED -> "设备已停用"
            PairingState.STORAGE_ERROR -> "设备凭证存储异常"
        }
        copy(card, title, JianquTypography.sectionSp, display = true)
        val explanation = when (pairing.state) {
            PairingState.UNREGISTERED -> "请联系运营人员获取一次性配对码，由现场人员输入。"
            PairingState.SUBMITTING -> "请等待结果，提交期间不能切换环境。"
            PairingState.UNCERTAIN -> "不要重复提交旧码。请联系运营核实设备状态，完成重置并获取新码。"
            PairingState.CREDENTIAL_PRESENT -> "本机已保存设备凭证，尚未完成真实租赁准入检查，暂不能进入桌面。"
            PairingState.AUTH_REQUIRED -> "请联系运营人员，核实并获取新的配对码。"
            PairingState.DEVICE_DISABLED -> "请联系运营人员重新启用设备并签发新码。"
            PairingState.STORAGE_ERROR -> "无法确认安全存储结果。请联系设备提供方，不要重复配对。"
        }
        copy(card, explanation, JianquTypography.bodySp, ui.muted, 12)
        if (pairing.disabledFact && pairing.state != PairingState.DEVICE_DISABLED) copy(card, "此前停用事实保留，直到安全保存新的设备凭证。", JianquTypography.bodyCompactSp, ui.muted, 12)
        pairing.hint?.let { copy(card, it, JianquTypography.bodyCompactSp, ui.danger, 12) }
        if (pairing.limited) copy(card, "请等待后台允许再次尝试。", JianquTypography.bodyCompactSp, ui.muted, 12)
        else when (pairing.state) {
            PairingState.UNREGISTERED -> action(card, "输入配对码", true, 20) { pairingDialog(submit) }
            PairingState.UNCERTAIN, PairingState.AUTH_REQUIRED, PairingState.DEVICE_DISABLED -> action(card, "已联系运营，重新配对", true, 20) {
                AlertDialog.Builder(activity).setTitle("确认运营已重置")
                    .setMessage("请先确认运营人员已核实本机、撤销旧凭证（停用时须重新启用），并提供新配对码。未确认前不要重新提交。")
                    .setNegativeButton("取消", null).setPositiveButton("确认已重置") { _, _ -> reset() }.show()
            }
            else -> Unit
        }
    }

    private fun pairingDialog(submit: (String) -> Boolean) {
        val input = EditText(activity).apply {
            hint = "12 位配对码"
            contentDescription = "12 位配对码"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_ACTION_DONE
            filters = arrayOf(InputFilter.LengthFilter(32))
            isSaveEnabled = false
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            setSingleLine(true)
        }
        val error = JianquTypography.text(activity, "", JianquTypography.bodyCompactSp, ui.danger, false).apply {
            visibility = View.GONE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val body = column().apply {
            setPadding(dp(24), dp(8), dp(24), dp(8))
            addView(input)
            addView(error)
        }
        val dialog = AlertDialog.Builder(activity).setTitle("输入设备配对码")
            .setMessage("请输入运营人员签发的一次性配对码。")
            .setView(body).setNegativeButton("取消", null).setPositiveButton("提交配对", null).create()
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.setOnDismissListener { input.text.clear() }
        dialog.show()
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val code = PairingCode.normalize(input.text.toString())
            if (code == null) {
                error.text = "请输入正确的 12 位配对码"
                error.visibility = View.VISIBLE
                return@setOnClickListener
            }
            submit(code)
            input.text.clear()
            dialog.dismiss()
        }
    }

    private fun utilityFeedback() = android.graphics.drawable.RippleDrawable(
        android.content.res.ColorStateList.valueOf(activity.getColor(R.color.jq_ripple)),
        null,
        JianquDrawables.shape(activity, ui.surface, JianquDimensions.tileRadiusDp)
    )

    private fun money(cents: Long): String =
        if (cents % 100 == 0L) "¥" + (cents / 100) else "¥" + String.format(java.util.Locale.ROOT, "%.2f", cents / 100.0)

    private fun displayTime(epochMs: Long): String =
        java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.CHINA).format(java.util.Date(epochMs))

    private fun statusLine(card: LinearLayout, checkout: LeaseCheckout) {
        checkout.message?.let { copy(card, it, JianquTypography.bodyCompactSp, ui.danger, 8) }
        if (checkout.limitedWaitSeconds > 0) copy(card, "请等待后台允许再次请求。", JianquTypography.supportingSp, ui.muted, 6)
    }

    private fun rental(card: LinearLayout, checkout: LeaseCheckout, state: DeviceAccess, changed: () -> Unit, retry: () -> Unit) {
        when (checkout.phase) {
            CheckoutPhase.IDLE, CheckoutPhase.LOADING -> {
                copy(card, "设备租赁", 19f, bold = true)
                copy(card, "正在读取租赁套餐…", JianquTypography.bodySp, ui.muted, 10)
            }
            CheckoutPhase.UNAVAILABLE -> {
                copy(card, "设备租赁", 19f, bold = true)
                copy(card, checkout.message ?: "当前没有可用的租赁套餐。", JianquTypography.bodySp, ui.muted, 10)
                action(card, "重新加载", true, 16) { checkout.load(changed) }
            }
            CheckoutPhase.CREATING -> {
                copy(card, "设备租赁", 19f, bold = true)
                copy(card, "正在向服务端创建订单…", JianquTypography.bodySp, ui.muted, 10)
                copy(card, "请勿重复提交。", JianquTypography.supportingSp, ui.muted, 6)
            }
            CheckoutPhase.PENDING, CheckoutPhase.CONFIRMING, CheckoutPhase.PAID_PENDING,
            CheckoutPhase.FULFILLED, CheckoutPhase.PAYMENT_EXCEPTION -> payment(card, checkout, changed, retry)
            else -> {
                copy(card, "设备租赁", 19f, bold = true)
                val plan = checkout.selectedPlan
                if (plan == null) {
                    copy(card, "当前没有可用的租赁套餐。", JianquTypography.bodySp, ui.muted, 10)
                    action(card, "重新加载", true, 16) { checkout.load(changed) }
                    return
                }
                val price = row()
                price.addView(JianquTypography.text(activity, money(plan.amountCents), 42f, ui.ink, true))
                price.addView(JianquTypography.text(activity, " / " + plan.termMonths + " 个月", JianquTypography.bodyEmphasisSp, ui.muted, false))
                add(card, price, 3)
                copy(card, "本机设备 · 以下单后服务端返回为准", JianquTypography.captionLargeSp, ui.muted, 2)
                if (plan.testOnly) copy(card, "测试配置 · 非商用定价", JianquTypography.supportingSp, ui.accentStrong, 4, bold = true)
                when (checkout.phase) {
                    CheckoutPhase.FAILED -> copy(card, checkout.message ?: "订单创建失败，请重试。", JianquTypography.bodyCompactSp, ui.danger, 8)
                    CheckoutPhase.TIMED_OUT -> copy(card, "订单已超时，请重新发起。", JianquTypography.bodyCompactSp, ui.danger, 8)
                    CheckoutPhase.CANCELLED -> copy(card, "订单已取消。", JianquTypography.bodyCompactSp, ui.muted, 8)
                    CheckoutPhase.CLOSED -> copy(card, "订单已关闭，请重新发起。", JianquTypography.bodyCompactSp, ui.muted, 8)
                    else -> Unit
                }
                copy(card, "选择租期", JianquTypography.bodyCompactSp, ui.muted, 12, bold = true)
                checkout.plans.chunked(2).forEach { plans ->
                    val choices = row()
                    plans.forEachIndexed { index, option ->
                        val selected = option.planId == checkout.selectedPlan?.planId
                        val choice = JianquTypography.text(activity, option.name + "  " + money(option.amountCents),
                            JianquTypography.bodyCompactSp, if (selected) ui.accentStrong else ui.ink, selected).apply {
                            gravity = Gravity.CENTER
                            minHeight = dp(JianquDimensions.compactActionHeightDp)
                            background = JianquDrawables.touch(activity, if (selected) ui.accentSoft else activity.getColor(R.color.jq_lease_glass_choice),
                                radius = JianquDimensions.tileRadiusDp, stroke = if (selected) ui.accentStrong else null)
                            contentDescription = option.name + " " + money(option.amountCents) + if (selected) " 已选" else ""
                            setOnClickListener { checkout.choose(option.planId); changed() }
                            isFocusable = true
                        }
                        choices.addView(choice, LinearLayout.LayoutParams(0, -2, 1f).apply { if (index > 0) leftMargin = dp(JianquSpacing.space8Dp) })
                    }
                    add(card, choices, 6)
                }
                action(card, (if (state == DeviceAccess.EXPIRED) "续租" else "立即开通") + " · " + money(plan.amountCents), true, 12) {
                    checkout.start(); changed()
                }
                copy(card, "价格由服务端套餐决定，客户端不提交金额。", JianquTypography.supportingSp, ui.muted, 8)
            }
        }
    }

    private fun payment(card: LinearLayout, checkout: LeaseCheckout, changed: () -> Unit, retry: () -> Unit) {
        val order = checkout.order
        if (order == null) {
            copy(card, "正在读取订单…", JianquTypography.bodySp, ui.muted, 10)
            return
        }
        val simulated = order.payment?.simulated == true
        val headline = if (simulated) "TEST 模拟支付 · 不产生真实扣款" else "支付二维码"
        add(card, JianquIcons.label(activity, R.drawable.ic_jq_wechat, headline, JianquTypography.headingSmallSp,
            ui.ink, if (simulated) ui.accentStrong else ui.wechatBrand).apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL })
        val summary = row()
        val size = if (wide) 180 else 220
        // A server-returned Native code is rendered only during a fresh payable
        // state. Never display a cached code after a failed refresh or expiry.
        val payment = order.payment
        val code = payment?.codeUrl?.takeIf {
            !simulated && payment.providerState == "payable" &&
                checkout.phase == CheckoutPhase.PENDING && order.orderState == "open" &&
                order.paymentState == "pending" && payment.expiresAt > System.currentTimeMillis()
        }
        val matrix = code?.let { cn.sanchuang.jianqu.device.nativePaymentQr(it, dp(size)) }
        val codeArea = FrameLayout(activity).apply {
            setBackgroundColor(android.graphics.Color.WHITE)
            if (matrix != null) {
                val pixels = IntArray(matrix.width * matrix.height) { index ->
                    if (matrix[index % matrix.width, index / matrix.width]) android.graphics.Color.BLACK else android.graphics.Color.WHITE
                }
                val bitmap = android.graphics.Bitmap.createBitmap(pixels, matrix.width, matrix.height, android.graphics.Bitmap.Config.ARGB_8888)
                addView(ImageView(activity).apply {
                    setImageBitmap(bitmap)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    contentDescription = "请使用微信扫描付款二维码"
                }, FrameLayout.LayoutParams(-1, -1))
            } else {
                contentDescription = if (simulated) "TEST 模拟支付区域，不展示二维码" else "当前无可付款二维码"
                val local = column().apply { gravity = Gravity.CENTER; setPadding(dp(10), dp(10), dp(10), dp(10)) }
                copy(local, if (simulated) "TEST" else "暂无付款二维码", JianquTypography.bodyEmphasisSp, android.graphics.Color.BLACK, 0, bold = true).gravity = Gravity.CENTER
                copy(local, if (simulated) "模拟支付，无二维码" else "请刷新订单确认渠道状态", JianquTypography.supportingSp, android.graphics.Color.DKGRAY, 4).gravity = Gravity.CENTER
                copy(local, if (simulated) "不会发起扣款" else "请勿重复付款或向个人转账", JianquTypography.supportingSp, android.graphics.Color.DKGRAY, 4).gravity = Gravity.CENTER
                addView(local, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
            }
        }
        summary.addView(codeArea, LinearLayout.LayoutParams(dp(size), dp(size)))
        val details = column()
        copy(details, money(order.amountCents), if (wide) JianquTypography.displayLargeSp else 38f, ui.ink, bold = true)
        copy(details, order.planName + " · " + order.termMonths + " 个月", JianquTypography.bodyCompactSp, ui.muted, 5)
        copy(details, "设备 " + order.deviceAssetCode, JianquTypography.bodyCompactSp, ui.ink, 5, bold = true)
        copy(details, order.deviceDisplayName, JianquTypography.supportingSp, ui.muted, 2)
        val paymentStatus = when (checkout.phase) {
            CheckoutPhase.CONFIRMING -> "正在确认支付，请勿重复付款"
            CheckoutPhase.PAID_PENDING -> "已收款，正在开通，请勿再次付款"
            CheckoutPhase.FULFILLED -> "已收款，租赁已开通"
            CheckoutPhase.PAYMENT_EXCEPTION -> "已收款，但开通异常"
            else -> if (simulated) "等待付款确认" else if (matrix != null) "请使用微信扫码付款" else "渠道状态待确认，请勿重复付款"
        }
        copy(details, paymentStatus, JianquTypography.bodyCompactSp,
            if (checkout.phase == CheckoutPhase.PAYMENT_EXCEPTION) ui.danger else if (checkout.phase == CheckoutPhase.FULFILLED) ui.success else ui.accentStrong, 8, bold = true)
        if (checkout.phase == CheckoutPhase.PAYMENT_EXCEPTION)
            copy(details, "请勿再次付款。款项已记录，请联系运营人工开通或退款处理。", JianquTypography.supportingSp, ui.danger, 4)
        if (order.payment?.expiresAt != null && checkout.phase != CheckoutPhase.FULFILLED && checkout.phase != CheckoutPhase.PAYMENT_EXCEPTION)
            copy(details, "支付期限至 " + displayTime(order.payment.expiresAt), JianquTypography.supportingSp, ui.muted, 4)
        summary.addView(details, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(JianquSpacing.space14Dp) })
        add(card, summary, 12)
        statusLine(card, checkout)
        when (checkout.phase) {
            CheckoutPhase.PENDING -> {
                if (simulated) action(card, "TEST · 模拟服务端确认支付", true, 12) {
                    if (checkout.simulate()) changed()
                }
                action(card, "刷新支付状态", simulated, 8) { checkout.refresh(); changed() }
                val cancel = JianquTypography.text(activity, "取消订单", JianquTypography.bodyCompactSp, ui.muted, true).apply {
                    gravity = Gravity.CENTER
                    minHeight = dp(JianquDimensions.compactActionHeightDp)
                    background = JianquDrawables.touch(activity, ui.surface)
                    setOnClickListener { checkout.cancel(); changed() }
                    isFocusable = true
                }
                add(card, cancel, 4)
            }
            CheckoutPhase.CONFIRMING -> {
                copy(card, "正在确认，请勿重复付款。", JianquTypography.bodyCompactSp, ui.accentStrong, 10, bold = true)
                action(card, "刷新支付状态", false, 8) { checkout.refresh(); changed() }
            }
            CheckoutPhase.PAID_PENDING -> action(card, "刷新支付状态", true, 10) { checkout.refresh(); changed() }
            CheckoutPhase.FULFILLED -> {
                copy(card, "本机租约已生效，正在重新验证设备准入。", JianquTypography.bodyCompactSp, ui.success, 8)
                action(card, "重新检查设备状态", true, 10, retry)
            }
            CheckoutPhase.PAYMENT_EXCEPTION -> action(card, "联系设备提供方", false, 10) { showSupport() }
            else -> Unit
        }
    }

    private fun showSupport() {
        val body = column().apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(JianquSpacing.space24Dp), dp(JianquSpacing.space12Dp), dp(JianquSpacing.space24Dp), dp(JianquSpacing.space10Dp))
        }
        add(body, JianquIcons.label(activity, R.drawable.ic_jq_wechat, "微信扫码联系客服", JianquTypography.bodyLargeSp, ui.ink, ui.wechatBrand))
        val placeholder = FrameLayout(activity).apply {
            background = JianquDrawables.shape(activity, ui.surfaceSecondary, JianquDimensions.cardRadiusDp)
            addView(JianquIcons.image(activity, R.drawable.ic_jq_qr_code, ui.muted),
                FrameLayout.LayoutParams(dp(76), dp(76), Gravity.CENTER))
            contentDescription = "客服二维码尚未配置"
        }
        body.addView(placeholder, LinearLayout.LayoutParams(dp(148), dp(148)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = dp(JianquSpacing.space16Dp)
        })
        copy(body, "客服二维码尚未配置", JianquTypography.bodySp, ui.ink, 12, bold = true).gravity = Gravity.CENTER
        copy(body, "请联系设备提供方。当前图案不可扫描。", JianquTypography.supportingSp, ui.muted, 8).gravity = Gravity.CENTER
        android.app.AlertDialog.Builder(activity)
            .setView(body)
            .setPositiveButton("关闭", null)
            .show()
    }
}
