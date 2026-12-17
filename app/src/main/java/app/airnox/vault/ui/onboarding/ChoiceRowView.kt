package app.airnox.vault.ui.onboarding

import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.DrawableRes
import app.airnox.vault.R
import app.airnox.vault.ui.components.IconTileView

/** A choice row (ChoiceCard): an optional icon on its tile, the title over its subtitle, and a chevron when the
 * row [leadsOn]. Main thread only. */
class ChoiceRowView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs, 0, R.style.Widget_AirNox_ChoiceRow) {

    private val iconView: IconTileView
    private val titleView: TextView
    private val subtitleView: TextView
    private val chevron: View

    init {
        LayoutInflater.from(context).inflate(R.layout.view_choice_row, this, true)
        iconView = findViewById(R.id.choice_icon)
        titleView = findViewById(R.id.choice_title)
        subtitleView = findViewById(R.id.choice_subtitle)
        chevron = findViewById(R.id.choice_chevron)
    }

    var title: CharSequence
        get() = titleView.text
        set(value) {
            titleView.text = value
        }

    var subtitle: CharSequence
        get() = subtitleView.text
        set(value) {
            subtitleView.text = value
        }

    /** The picture on the tile; 0 for no tile. */
    @DrawableRes
    var iconRes: Int = 0
        set(value) {
            field = value
            if (value == 0) iconView.setImageDrawable(null) else iconView.setImageResource(value)
            iconView.visibility = if (value == 0) View.GONE else View.VISIBLE
        }

    /** Whether a tap leads to the next screen: the chevron, and the row as one touch target. */
    var leadsOn: Boolean = false
        set(value) {
            field = value
            chevron.visibility = if (value) View.VISIBLE else View.GONE
            isClickable = value
            isFocusable = value
        }

    init {
        val a = context.obtainStyledAttributes(attrs, R.styleable.ChoiceRowView)
        try {
            title = a.getText(R.styleable.ChoiceRowView_android_title) ?: ""
            subtitle = a.getText(R.styleable.ChoiceRowView_android_subtitle) ?: ""
            iconRes = a.getResourceId(R.styleable.ChoiceRowView_android_icon, 0)
            leadsOn = a.getBoolean(R.styleable.ChoiceRowView_leadsOn, false)
        } finally {
            a.recycle()
        }
    }
}
