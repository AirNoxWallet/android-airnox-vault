package app.airnox.vault.ui.components

import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import app.airnox.vault.R
import app.airnox.vault.chain.HumanHashInput

/** An address in full, under its [label] when it has one, with its picture at the start. The picture's square is
 * always there: an address on a chain without pictures shows it empty. */
class AddressBlockView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs, 0, R.style.Widget_AirNox_AddressBlock) {

    /** The hh picture, drawn at its own size. */
    val pictureView: HashImageView

    /** The address in groups. */
    val segments: AddressSegmentsView

    private val labelView: TextView

    init {
        LayoutInflater.from(context).inflate(R.layout.view_address_block, this, true)
        pictureView = findViewById(R.id.address_picture)
        segments = findViewById(R.id.address_segments)
        labelView = findViewById(R.id.address_label)
        val a = context.obtainStyledAttributes(attrs, R.styleable.AddressBlockView)
        try {
            segments.address = a.getString(R.styleable.AddressBlockView_android_text).orEmpty()
            segments.copyOnTap = a.getBoolean(R.styleable.AddressBlockView_copyOnTap, false)
            labelView.text = a.getText(R.styleable.AddressBlockView_android_title) ?: ""
        } finally {
            a.recycle()
        }
        labelView.visibility = if (labelView.text.isEmpty()) View.GONE else View.VISIBLE
    }

    /** The address shown, exactly as it arrived. */
    var address: String
        get() = segments.address
        set(value) {
            segments.address = value
        }

    /** The words over the block ("To:"); none when empty. */
    var label: CharSequence
        get() = labelView.text
        set(value) {
            labelView.text = value
            labelView.visibility = if (value.isEmpty()) View.GONE else View.VISIBLE
        }

    /** The address's hh input, or null for an empty square. */
    var picture: HumanHashInput.Canonical?
        get() = pictureView.input
        set(value) {
            pictureView.input = value
        }
}
