package cn.sanchuang.jianqu

import android.content.Context
import android.view.Gravity
import android.widget.TextView

/**
 * Consistent full-page primary/secondary/danger action affordances.
 * Layout and click meaning remain owned by each feature screen.
 */
internal object JianquPageActions {
    enum class Kind { PRIMARY, SECONDARY, DANGER }

    fun button(context: Context, label: String, kind: Kind = Kind.SECONDARY,
               textSizeSp: Float = JianquTypography.bodySp,
               onClick: () -> Unit): TextView {
        val ui = JianquColors(context)
        val density = context.resources.displayMetrics.density
        fun px(n: Int) = (density * n + .5f).toInt()
        val fill = when (kind) {
            Kind.PRIMARY -> ui.accentStrong
            Kind.SECONDARY -> ui.surface
            Kind.DANGER -> ui.danger
        }
        val color = when (kind) {
            Kind.PRIMARY -> ui.onAccent
            Kind.SECONDARY -> ui.accentStrong
            Kind.DANGER -> ui.onDanger
        }
        return JianquTypography.text(context, label, textSizeSp, color, true).apply {
            gravity = Gravity.CENTER
            minimumHeight = px(JianquDimensions.largeActionHeightDp)
            setPadding(px(JianquSpacing.space12Dp), px(JianquSpacing.space12Dp),
                px(JianquSpacing.space12Dp), px(JianquSpacing.space12Dp))
            background = JianquDrawables.touch(context, fill,
                JianquDimensions.tileRadiusDp,
                if (kind == Kind.SECONDARY) ui.border else null)
            isFocusable = true
            isClickable = true
            contentDescription = label
            setOnClickListener { onClick() }
        }
    }
}
