package app.airnox.vault.ui.components

import android.content.Context
import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.TextAppearanceSpan
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import app.airnox.vault.R

/** A key/value row (FieldRow): the label over the value, or with `app:inline` the label and the value on one line,
 * the value wrapping under itself; the value in figures when [mono], and a [secondary] line under it when set.
 * Main thread only. */
class FieldRowView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs, 0, R.style.Widget_AirNox_FieldRow) {

    private val inline: Boolean
    private val rail: View
    private val labelView: TextView
    private val valueView: TextView
    private val secondaryView: TextView

    init {
        val a = context.obtainStyledAttributes(attrs, R.styleable.FieldRowView)
        inline = try {
            a.getBoolean(R.styleable.FieldRowView_inline, false)
        } finally {
            a.recycle()
        }
        LayoutInflater.from(context).inflate(if (inline) R.layout.view_field_line else R.layout.view_field_row, this, true)
        rail = findViewById(R.id.field_rail)
        labelView = findViewById(R.id.field_label)
        valueView = findViewById(R.id.field_value)
        secondaryView = findViewById(R.id.field_secondary)
    }

    var label: CharSequence
        get() = labelView.text
        set(value) {
            labelView.text = value
        }

    var value: CharSequence
        get() = valueView.text
        set(value) {
            valueView.text = value
        }

    /** The line under the value; none when empty. */
    var secondary: CharSequence
        get() = secondaryView.text
        set(value) {
            secondaryView.text = value
            secondaryView.visibility = if (value.isEmpty()) View.GONE else View.VISIBLE
        }

    var mono: Boolean = false
        set(value) {
            field = value
            valueView.setTextAppearance(
                if (value) R.style.TextAppearance_AirNox_BodyS_Figures else R.style.TextAppearance_AirNox_Body,
            )
        }

    var attested: Boolean = false
        set(value) {
            field = value
            rail.visibility = if (value) View.VISIBLE else View.GONE
        }

    /** Shows [line], one string that placed [SLOT] where the value goes ("Fee cap: " + [SLOT]), with [value] in
     * that place: the words before it are the label, any after it follow the value ([lineParts]). */
    fun setLine(line: String, value: CharSequence) {
        val (before, after) = lineParts(line)
        label = before
        this.value = if (after.isEmpty()) value else SpannableStringBuilder(value).append(asLabel(after))
    }

    // Words of the line after its value, drawn as the label is.
    private fun asLabel(words: String): CharSequence = SpannableString(words).apply {
        setSpan(TextAppearanceSpan(context, R.style.TextAppearance_AirNox_Body), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        setSpan(ForegroundColorSpan(labelView.currentTextColor), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    // Inline, a label takes at most its share of the line and wraps within it: the value keeps the rest.
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (inline && MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            labelView.maxWidth = (MeasureSpec.getSize(widthMeasureSpec) * LABEL_MAX_SHARE).toInt()
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    init {
        val a = context.obtainStyledAttributes(attrs, R.styleable.FieldRowView)
        try {
            label = a.getText(R.styleable.FieldRowView_android_title) ?: ""
            value = a.getText(R.styleable.FieldRowView_android_text) ?: ""
            secondary = a.getText(R.styleable.FieldRowView_secondary) ?: ""
            mono = a.getBoolean(R.styleable.FieldRowView_mono, false)
            attested = a.getBoolean(R.styleable.FieldRowView_attested, false)
        } finally {
            a.recycle()
        }
    }

    companion object {
        /** What a line string is formatted with, to find where its value goes: a private-use character. */
        const val SLOT = ""

        /** The most of an inline line its label takes. */
        const val LABEL_MAX_SHARE = 0.5f
    }
}

/** [line] split at [FieldRowView.SLOT]: the words before it, trimmed, and the words after it with the spacing the
 * line gives them, trimmed at the end. */
internal fun lineParts(line: String): Pair<String, String> {
    val at = line.indexOf(FieldRowView.SLOT)
    if (at < 0) return line.trim() to ""
    return line.substring(0, at).trim() to line.substring(at + FieldRowView.SLOT.length).trimEnd()
}
