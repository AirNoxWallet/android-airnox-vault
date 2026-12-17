package app.airnox.vault.ui.components

import android.content.Context
import android.content.res.ColorStateList
import android.util.AttributeSet
import androidx.appcompat.widget.AppCompatImageView
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.ColorUtils
import app.airnox.vault.R
import com.google.android.material.color.MaterialColors
import kotlin.math.roundToInt

/** A line icon on a rounded tile (IconTile): the icon in the [tone]'s colour over a wash of it, at the standard
 * icon size whatever the drawable's own, so a hero drawable fits a row. Main thread only. */
class IconTileView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : AppCompatImageView(context, attrs) {

    var tone: NoticeTone = NoticeTone.Info
        set(value) {
            field = value
            val colour = MaterialColors.getColor(this, value.colourAttr)
            val wash = (ResourcesCompat.getFloat(resources, R.dimen.wash_accent) * OPAQUE).roundToInt()
            imageTintList = ColorStateList.valueOf(colour)
            backgroundTintList = ColorStateList.valueOf(ColorUtils.setAlphaComponent(colour, wash))
        }

    init {
        val a = context.obtainStyledAttributes(attrs, R.styleable.IconTileView)
        try {
            tone = NoticeTone.entries[a.getInt(R.styleable.IconTileView_noticeTone, NoticeTone.Info.ordinal)]
        } finally {
            a.recycle()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val icon = resources.getDimensionPixelSize(R.dimen.icon_size)
        setMeasuredDimension(
            resolveSize(icon + paddingLeft + paddingRight, widthMeasureSpec),
            resolveSize(icon + paddingTop + paddingBottom, heightMeasureSpec),
        )
    }

    private companion object {
        const val OPAQUE = 255
    }
}
