package app.airnox.vault.ui.components

import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import app.airnox.vault.R

/** A row of a settings card: the title over a one-line subtitle, and at the end the current value. A row that
 * [opensList] shows its value in the accent with a chevron after it, as the sign that a tap offers the choices; an
 * [actionRow] is a thing to do, its title in the accent. Main thread only. */
class SettingRowView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs, 0, R.style.Widget_AirNox_SettingRow) {

    private val titleView: TextView
    private val subtitleView: TextView
    private val valueView: TextView
    private val chevron: ImageView

    init {
        LayoutInflater.from(context).inflate(R.layout.view_setting_row, this, true)
        titleView = findViewById(R.id.setting_title)
        subtitleView = findViewById(R.id.setting_subtitle)
        valueView = findViewById(R.id.setting_value)
        chevron = findViewById(R.id.setting_chevron)
    }

    var title: CharSequence
        get() = titleView.text
        set(value) {
            titleView.text = value
        }

    /** The line under the title; none when empty. */
    var subtitle: CharSequence
        get() = subtitleView.text
        set(value) {
            subtitleView.text = value
            subtitleView.visibility = if (value.isEmpty()) View.GONE else View.VISIBLE
        }

    /** The current value; none when empty. */
    var value: CharSequence
        get() = valueView.text
        set(value) {
            valueView.text = value
            valueView.visibility = if (value.isEmpty()) View.GONE else View.VISIBLE
        }

    var opensList: Boolean = false
        set(value) {
            field = value
            chevron.visibility = if (value) View.VISIBLE else View.GONE
            valueView.setTextColor(
                ContextCompat.getColorStateList(
                    context,
                    if (value) R.color.anx_setting_row_accent else R.color.anx_setting_row_secondary,
                ),
            )
        }

    var actionRow: Boolean = false
        set(value) {
            field = value
            titleView.setTextColor(
                ContextCompat.getColorStateList(
                    context,
                    if (value) R.color.anx_setting_row_accent else R.color.anx_setting_row_title,
                ),
            )
        }

    var mono: Boolean = false
        set(value) {
            field = value
            valueView.setTextAppearance(
                if (value) R.style.TextAppearance_AirNox_Body_Figures else R.style.TextAppearance_AirNox_Body,
            )
        }

    // The value takes at most half the row, so a long one (a translation, en-XA) wraps under itself instead of
    // squeezing the title into a column; set only when it changes, as a set asks for another layout.
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            val half = (MeasureSpec.getSize(widthMeasureSpec) - paddingStart - paddingEnd) / 2
            if (valueView.maxWidth != half) valueView.maxWidth = half
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    // The parts draw the row's state: a ViewGroup does not pass its enabled state down by itself.
    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        listOf(titleView, subtitleView, valueView, chevron).forEach { it.isEnabled = enabled }
    }

    init {
        val a = context.obtainStyledAttributes(attrs, R.styleable.SettingRowView)
        try {
            title = a.getText(R.styleable.SettingRowView_android_title) ?: ""
            subtitle = a.getText(R.styleable.SettingRowView_android_subtitle) ?: ""
            value = a.getText(R.styleable.SettingRowView_android_text) ?: ""
            mono = a.getBoolean(R.styleable.SettingRowView_mono, false)
            opensList = a.getBoolean(R.styleable.SettingRowView_opensList, false)
            actionRow = a.getBoolean(R.styleable.SettingRowView_actionRow, false)
        } finally {
            a.recycle()
        }
    }
}
