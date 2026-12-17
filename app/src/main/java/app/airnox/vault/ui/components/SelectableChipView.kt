package app.airnox.vault.ui.components

import android.content.Context
import android.util.AttributeSet
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import app.airnox.vault.R
import com.google.android.material.textview.MaterialTextView

/** A pill-shaped single choice (SelectableChip): filled with the selected accent while [isSelected], else the
 * neutral fill (the theme's `anxSelectableChipStyle`) or, inside a segmented track, none
 * (`Widget.AirNox.SelectableChip.InTrack`). Main thread only. */
class SelectableChipView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : MaterialTextView(context, attrs, R.attr.anxSelectableChipStyle) {

    init {
        accessibilityDelegate = ClickLabel(Button::class.java.name) {
            context.getString(R.string.components_select, text)
        }
    }

    // A text view does not report its own selection to a screen reader; the chip's whole point is which one is.
    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.isSelected = isSelected
    }
}
