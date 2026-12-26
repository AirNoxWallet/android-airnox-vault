package app.airnox.vault.ui.shell

import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.LinearLayout
import androidx.annotation.IdRes
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import app.airnox.vault.R
import app.airnox.vault.ui.address.HomeDestination
import app.airnox.vault.ui.components.ClickLabel

/** The navigation drawer's content (`view_nav_drawer.xml`): a header naming the app, one entry per
 * [HomeDestination] in its order, and pinned to the bottom edge About, a divider and Lock. Main thread only. */
class NavDrawerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs, 0, R.style.Widget_AirNox_NavDrawer) {

    var onDestination: ((HomeDestination) -> Unit)? = null
    var onAbout: (() -> Unit)? = null
    var onLock: (() -> Unit)? = null

    private val about: View
    private val lock: View
    private val destinations: List<View>

    init {
        LayoutInflater.from(context).inflate(R.layout.view_nav_drawer, this)
        about = findViewById(R.id.nav_about)
        lock = findViewById(R.id.nav_lock)
        destinations = HomeDestination.entries.map { findViewById(drawerIdOf(it)) }
        destinations.forEach { row -> row.setOnClickListener { onDestination?.invoke(destinationOfDrawer(it.id)) } }
        about.setOnClickListener { onAbout?.invoke() }
        lock.setOnClickListener { onLock?.invoke() }
        // The class only: each entry's word is its name, and a click label that repeated it would be read twice.
        (destinations + about + lock).forEach {
            it.accessibilityDelegate = ClickLabel(Button::class.java.name, emptyList()) { "" }
        }
        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
    }

    /** Marks [destination]'s entry, or About's when [about], as the screen shown; every other entry is unmarked. */
    fun mark(destination: HomeDestination?, about: Boolean) {
        destinations.forEach { it.isSelected = destination != null && it.id == drawerIdOf(destination) }
        this.about.isSelected = about
    }

    /** Moves the focus, and a screen reader's, to the first entry: the drawer has just opened. */
    fun focusFirst() = destinations.first().takeFocus()
}

/** Gives [this] the input focus where the touch mode allows it, and a screen reader's focus. */
internal fun View.takeFocus() {
    requestFocus()
    performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
}

/** The navigation drawer's entry for this destination (`res/layout/view_nav_drawer.xml`). */
@IdRes
fun drawerIdOf(destination: HomeDestination): Int = when (destination) {
    HomeDestination.Addresses -> R.id.nav_addresses
    HomeDestination.Contacts -> R.id.nav_contacts
    HomeDestination.WaitForDesktop -> R.id.nav_findable
    HomeDestination.Journal -> R.id.nav_journal
    HomeDestination.Settings -> R.id.nav_settings
}

internal fun destinationOfDrawer(@IdRes id: Int): HomeDestination = HomeDestination.entries.first { drawerIdOf(it) == id }
