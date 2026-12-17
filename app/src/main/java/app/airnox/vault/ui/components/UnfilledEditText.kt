package app.airnox.vault.ui.components

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.view.ViewStructure
import android.view.autofill.AutofillValue
import com.google.android.material.textfield.TextInputEditText

/** A text input autofill gets nothing from: it starts no fill session, and its place in the structure of a session
 * another view started says no text. Main thread only. */
open class UnfilledEditText @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = androidx.appcompat.R.attr.editTextStyle,
) : TextInputEditText(context, attrs, defStyleAttr) {

    init {
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
    }

    override fun getAutofillType(): Int = View.AUTOFILL_TYPE_NONE

    override fun getAutofillValue(): AutofillValue? = null

    override fun onProvideAutofillStructure(structure: ViewStructure, flags: Int) = Unit
}
