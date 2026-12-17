package app.airnox.vault.ui.onboarding

import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.TextView
import app.airnox.vault.R

/** One seed mode of a single choice (SeedModeSelector): a radio dot, the mode's name over what it is, on a card of
 * its own. Main thread only. */
class SeedModeRowView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs, 0, R.style.Widget_AirNox_SeedModeRow) {

    init {
        LayoutInflater.from(context).inflate(R.layout.view_seed_mode_row, this, true)
        val a = context.obtainStyledAttributes(attrs, R.styleable.SeedModeRowView)
        try {
            findViewById<TextView>(R.id.seed_mode_title).text = a.getText(R.styleable.SeedModeRowView_android_title)
            findViewById<TextView>(R.id.seed_mode_subtitle).text = a.getText(R.styleable.SeedModeRowView_android_subtitle)
        } finally {
            a.recycle()
        }
    }

    override fun getAccessibilityClassName(): CharSequence = RadioButton::class.java.name

    // Checked, and not selected as well: a screen reader would say both.
    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.isCheckable = true
        info.isChecked = isSelected
        info.isSelected = false
    }
}
