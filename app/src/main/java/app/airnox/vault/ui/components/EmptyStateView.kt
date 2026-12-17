package app.airnox.vault.ui.components

import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.widget.LinearLayout
import android.widget.TextView
import app.airnox.vault.R

/** The shared empty state (EmptyState): a neutral icon slot, a title and a sentence, centred, so every list with
 * nothing in it yet reads the same. Main thread only. */
class EmptyStateView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs, 0, R.style.Widget_AirNox_EmptyState) {

    private val titleView: TextView
    private val textView: TextView

    init {
        LayoutInflater.from(context).inflate(R.layout.view_empty_state, this, true)
        titleView = findViewById(R.id.empty_title)
        textView = findViewById(R.id.empty_text)
        val a = context.obtainStyledAttributes(attrs, R.styleable.EmptyStateView)
        try {
            titleView.text = a.getText(R.styleable.EmptyStateView_android_title) ?: ""
            textView.text = a.getText(R.styleable.EmptyStateView_android_text) ?: ""
        } finally {
            a.recycle()
        }
    }

    var title: CharSequence
        get() = titleView.text
        set(value) {
            titleView.text = value
        }

    var text: CharSequence
        get() = textView.text
        set(value) {
            textView.text = value
        }
}
