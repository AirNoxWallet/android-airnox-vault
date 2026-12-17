package app.airnox.vault.ui.journal

import android.content.Context
import android.content.res.ColorStateList
import android.util.AttributeSet
import androidx.annotation.AttrRes
import androidx.appcompat.widget.AppCompatImageView
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.ColorUtils
import app.airnox.vault.R
import com.google.android.material.color.MaterialColors
import kotlin.math.roundToInt

/** A journal row's badge: the kind's icon in its [role]'s colour over a wash of it at the `wash_badge` opacity, as
 * a status tag is; the neutral role is the tertiary text colour on the alternate surface. Main thread only. */
class JournalBadgeView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : AppCompatImageView(context, attrs) {

    var role: JournalRole = JournalRole.NEUTRAL
        set(value) {
            field = value
            val colour = MaterialColors.getColor(this, colourOf(value))
            imageTintList = ColorStateList.valueOf(colour)
            val wash = if (value == JournalRole.NEUTRAL) {
                MaterialColors.getColor(this, R.attr.anxColorSurfaceAlt)
            } else {
                ColorUtils.setAlphaComponent(colour, (ResourcesCompat.getFloat(resources, R.dimen.wash_badge) * OPAQUE).roundToInt())
            }
            backgroundTintList = ColorStateList.valueOf(wash)
        }

    init {
        role = JournalRole.NEUTRAL
    }

    private companion object {
        const val OPAQUE = 255

        @AttrRes
        fun colourOf(role: JournalRole): Int = when (role) {
            JournalRole.SUCCESS -> R.attr.anxColorSuccess
            JournalRole.WARNING -> R.attr.anxColorWarning
            JournalRole.DANGER -> R.attr.anxColorDanger
            JournalRole.NEUTRAL -> R.attr.anxColorTextTertiary
        }
    }
}
