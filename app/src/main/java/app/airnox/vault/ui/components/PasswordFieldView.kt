package app.airnox.vault.ui.components

import android.content.Context
import android.text.method.PasswordTransformationMethod
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import app.airnox.vault.R
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import java.nio.CharBuffer

/** Masked password entry with a show and hide toggle. The input asks the keyboard not to learn what is typed and
 * is invisible to autofill. An accessibility service reads what the screen shows: the mask while it is masked. */
class PasswordFieldView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : TextInputLayout(context, attrs, R.attr.anxPasswordFieldStyle) {

    val input: TextInputEditText

    init {
        val a = context.obtainStyledAttributes(attrs, R.styleable.PasswordFieldView)
        val secret = try {
            a.getBoolean(R.styleable.PasswordFieldView_secretInput, false)
        } finally {
            a.recycle()
        }
        val parts = if (secret) R.layout.view_password_field_secret else R.layout.view_password_field
        // The layout's own context, not the constructor's: it carries the style's overlay, which gives the input no
        // background of its own, and the box is drawn only then.
        LayoutInflater.from(this.context).inflate(parts, this, true)
        input = findViewById(R.id.password_input)
        setTextInputAccessibilityDelegate(MaskedReading(this))
    }

    /** Hands over what is typed as an array the caller owns, and empties the field. */
    fun take(): CharArray {
        val text = input.text ?: return CharArray(0)
        val taken = CharArray(text.length)
        text.getChars(0, text.length, taken, 0)
        text.replace(0, text.length, CharBuffer.wrap(CharArray(taken.size)))
        text.clear()
        return taken
    }

    // TextInputLayout's own delegate puts the input's text into the node as typed, masked or not; the platform's
    // node carries the mask. This one puts the mask back while the input is masked.
    private class MaskedReading(layout: TextInputLayout) : TextInputLayout.AccessibilityDelegate(layout) {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfoCompat) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            val input = host as? TextView ?: return
            val mask = input.transformationMethod as? PasswordTransformationMethod ?: return
            val typed = input.text
            if (typed.isNullOrEmpty()) return
            info.text = mask.getTransformation(typed, input).toString()
        }
    }
}
