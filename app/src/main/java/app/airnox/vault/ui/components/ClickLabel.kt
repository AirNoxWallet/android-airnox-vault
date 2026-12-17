package app.airnox.vault.ui.components

import android.view.View
import android.view.accessibility.AccessibilityNodeInfo

/** Names what a tap, or each of the [actions] given ([AccessibilityNodeInfo.ACTION_LONG_CLICK] for a press and
 * hold), does for a screen reader ("double tap to copy address"), and optionally the kind of control it announces
 * ([className], e.g. a Button for a tappable text). */
internal class ClickLabel(
    private val className: String? = null,
    private val actions: List<Int> = listOf(AccessibilityNodeInfo.ACTION_CLICK),
    private val label: () -> CharSequence,
) : View.AccessibilityDelegate() {
    override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(host, info)
        if (className != null) info.className = className
        actions.forEach { info.addAction(AccessibilityNodeInfo.AccessibilityAction(it, label())) }
    }
}
