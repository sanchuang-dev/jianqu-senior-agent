package cn.sanchuang.jianqu

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import cn.sanchuang.jianqu.environment.EnvironmentSession

/** UI entry only. Third-party rewards and offers require a separate verified integration. */
class LifeBenefitsActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!EnvironmentSession.get(this).allowsPrototype) { finish(); return }
        val ui = JianquColors(this)
        fun dp(value: Int) = (value * resources.displayMetrics.density + .5f).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(ui.background)
            addView(JianquPageHeader.create(this@LifeBenefitsActivity, "生活福利", onBack = { finish() }))
            val body = LinearLayout(this@LifeBenefitsActivity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(24), dp(24), dp(24), dp(24))
                addView(ImageView(this@LifeBenefitsActivity).apply {
                    setImageResource(R.drawable.jq_home_benefits)
                    importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(dp(72), dp(72)))
                addView(JianquTypography.text(this@LifeBenefitsActivity, "暂无可领取的福利", JianquTypography.headingCompactSp, ui.ink, true).apply {
                    gravity = Gravity.CENTER
                }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })
                addView(JianquTypography.text(this@LifeBenefitsActivity, "福利服务尚未接入。", JianquTypography.bodySp, ui.muted, false).apply {
                    gravity = Gravity.CENTER
                }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
            }
            addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        if (!EnvironmentSession.get(this).allowsPrototype) finish()
    }
}
