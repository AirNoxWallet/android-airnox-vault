package app.airnox.vault.ui.components

import android.content.Context
import android.content.res.ColorStateList
import android.util.AttributeSet
import androidx.annotation.ColorInt
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.ColorUtils
import app.airnox.vault.R
import com.google.android.material.textview.MaterialTextView
import kotlin.math.roundToInt

/** A short status tag (TintBadge: PENDING, COLD, TESTNET, ...): its words in the caller's [tint], over a wash of
 * that tint at the `wash_badge` opacity, so a tag looks the same on every screen whatever its colour. Main thread
 * only. */
class TintBadgeView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : MaterialTextView(context, attrs, R.attr.anxTintBadgeStyle) {

    @ColorInt
    var tint: Int = 0
        set(value) {
            field = value
            setTextColor(value)
            val wash = (ResourcesCompat.getFloat(resources, R.dimen.wash_badge) * OPAQUE).roundToInt()
            backgroundTintList = ColorStateList.valueOf(ColorUtils.setAlphaComponent(value, wash))
        }

    init {
        val a = context.obtainStyledAttributes(attrs, R.styleable.TintBadgeView)
        try {
            tint = a.getColor(R.styleable.TintBadgeView_badgeTint, currentTextColor)
        } finally {
            a.recycle()
        }
    }

    private companion object {
        const val OPAQUE = 255
    }
}
