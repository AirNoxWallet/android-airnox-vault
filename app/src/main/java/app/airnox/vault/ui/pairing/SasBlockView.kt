package app.airnox.vault.ui.pairing

import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.widget.LinearLayout
import android.widget.TextView
import app.airnox.vault.R

/** The Short Authentication String (SasBlock), shown identically on both screens for the person to compare: one
 * cell per character, in figures, laid out left to right in every locale because the order is the protocol's. Main
 * thread only. */
class SasBlockView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs, 0, R.style.Widget_AirNox_SasBlock) {

    /** The SAS shown, one cell per character. */
    var sas: String = ""
        set(value) {
            field = value
            removeAllViews()
            val inflater = LayoutInflater.from(context)
            for (ch in value) {
                val cell = inflater.inflate(R.layout.item_sas_cell, this, false) as TextView
                cell.text = ch.toString()
                addView(cell)
            }
        }

    init {
        val a = context.obtainStyledAttributes(attrs, R.styleable.SasBlockView)
        try {
            sas = a.getString(R.styleable.SasBlockView_android_text).orEmpty()
        } finally {
            a.recycle()
        }
    }
}
