package cn.sanchuang.jianqu

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout

/**
 * Common second-level page chrome. The parent is a visual breadcrumb, never
 * a replacement for the caller's actual back/state/privacy semantics.
 */
internal object JianquPageHeader {
    private fun dp(context: Context, n: Int) =
        (context.resources.displayMetrics.density * n + .5f).toInt()

    // Retained for modal controls that have only one compact icon slot.
    fun backButton(context: Context, description: String, onBack: () -> Unit): View =
        FrameLayout(context).apply {
            val ui = JianquColors(context)
            background = RippleDrawable(ColorStateList.valueOf(context.getColor(R.color.jq_ripple)),
                null, JianquDrawables.shape(context, Color.WHITE, JianquDimensions.tileRadiusDp))
            minimumWidth = dp(context, JianquDimensions.compactActionHeightDp)
            minimumHeight = minimumWidth
            contentDescription = description
            isFocusable = true
            addView(JianquIcons.image(context, R.drawable.ic_jq_glass_back, ui.ink),
                FrameLayout.LayoutParams(dp(context, JianquDimensions.navigationIconDp),
                    dp(context, JianquDimensions.navigationIconDp), Gravity.CENTER))
            setOnClickListener { onBack() }
        }

    private fun labeledBack(context: Context, label: String, onBack: () -> Unit) =
        LinearLayout(context).apply {
            val ui = JianquColors(context)
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(context, JianquDimensions.largeActionHeightDp)
            setPadding(dp(context, JianquSpacing.space10Dp),
                dp(context, JianquSpacing.space8Dp),
                dp(context, JianquSpacing.space10Dp),
                dp(context, JianquSpacing.space8Dp))
            background = JianquDrawables.touch(context, ui.surface,
                JianquDimensions.tileRadiusDp, ui.border)
            contentDescription = label
            isFocusable = true
            isClickable = true
            addView(JianquIcons.image(context, R.drawable.ic_jq_glass_back, ui.ink).apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp(context, JianquDimensions.navigationIconDp),
                dp(context, JianquDimensions.navigationIconDp)))
            addView(JianquTypography.text(context, label,
                JianquTypography.supportingSp, ui.ink, true).apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                maxLines = 2
            }, LinearLayout.LayoutParams(-2, -2).apply {
                leftMargin = dp(context, JianquSpacing.space4Dp)
            })
            setOnClickListener { onBack() }
        }

    /**
     * Status is never hidden based on screen width. On narrow screens it flows
     * below the title instead of competing for horizontal space with navigation.
     */
    fun create(context: Context, title: String, backDescription: String = "返回桌面",
               status: String? = null, statusColor: Int? = null,
               parentTitle: String = "桌面", breadcrumb: String? = null,
               onBack: () -> Unit): LinearLayout = LinearLayout(context).apply {
        val ui = JianquColors(context)
        fun px(n: Int) = dp(context, n)
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(ui.background)

        val main = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = px(72)
            setPadding(px(JianquSpacing.space12Dp), px(JianquSpacing.space8Dp),
                px(JianquSpacing.space16Dp), px(JianquSpacing.space8Dp))
        }
        main.addView(labeledBack(context,
            JianquPageNavigation.backLabel(backDescription, parentTitle), onBack),
            LinearLayout.LayoutParams(-2, -2))

        val location = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val hierarchy = breadcrumb ?: JianquPageNavigation.path(parentTitle)
        location.addView(JianquTypography.text(context,
            hierarchy, JianquTypography.supportingSp,
            ui.muted, false).apply {
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.START
                contentDescription = hierarchy
            })
        location.addView(JianquTypography.text(context, title,
            JianquTypography.navigationTitleSp, ui.ink, true).apply {
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
        main.addView(location, LinearLayout.LayoutParams(0, -2, 1f).apply {
            leftMargin = px(JianquSpacing.space12Dp)
        })
        addView(main, LinearLayout.LayoutParams(-1, -2))

        if (!status.isNullOrBlank()) {
            val state = JianquTypography.text(context, status,
                JianquTypography.supportingSp, statusColor ?: ui.muted, true).apply {
                setPadding(px(JianquSpacing.space12Dp), px(JianquSpacing.space8Dp),
                    px(JianquSpacing.space12Dp), px(JianquSpacing.space8Dp))
                background = JianquDrawables.shape(context, ui.surfaceSecondary,
                    JianquDimensions.tileRadiusDp)
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            }
            addView(state, LinearLayout.LayoutParams(-1, -2).apply {
                leftMargin = px(JianquSpacing.space16Dp)
                rightMargin = px(JianquSpacing.space16Dp)
                bottomMargin = px(JianquSpacing.space8Dp)
            })
        }
        addView(View(context).apply { setBackgroundColor(ui.border) },
            LinearLayout.LayoutParams(-1, px(1)))
    }
}
