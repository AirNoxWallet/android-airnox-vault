package app.airnox.vault.ui.shell

import android.view.View
import android.view.ViewTreeObserver
import androidx.activity.OnBackPressedCallback
import androidx.activity.OnBackPressedDispatcher
import androidx.core.view.GravityCompat
import androidx.drawerlayout.widget.DrawerLayout
import androidx.lifecycle.LifecycleOwner
import app.airnox.vault.R

/** The navigation drawer: only [open] opens it, no edge swipe does. It never stays open over a screen with no menu
 * button. */
internal class NavDrawerHost(
    private val layout: DrawerLayout,
    private val drawer: NavDrawerView,
    private val owner: LifecycleOwner,
    private val dispatcher: OnBackPressedDispatcher,
) {
    private var opener: View? = null
    private val back = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = close()
    }

    // Read before every frame while the drawer is open; a frame drawn with its burger gone is cancelled and drawn
    // again with the drawer closed.
    private val burgerGone = ViewTreeObserver.OnPreDrawListener {
        if (opener?.isShown != false) {
            true
        } else {
            closeNow()
            false
        }
    }

    init {
        // What a screen reader announces as the drawer opens, at the start edge too: DrawerLayout stores a title for
        // the physical edge the relative one resolves to when it is set, before this window's layout direction is
        // known, and the end edge is the left one in a right-to-left locale.
        val title = layout.context.getString(R.string.nav_drawer_title)
        layout.setDrawerTitle(GravityCompat.START, title)
        layout.setDrawerTitle(GravityCompat.END, title)
        layout.setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED, GravityCompat.END)
        layout.addDrawerListener(
            object : DrawerLayout.SimpleDrawerListener() {
                override fun onDrawerOpened(drawerView: View) {
                    layout.setDrawerLockMode(DrawerLayout.LOCK_MODE_UNLOCKED, GravityCompat.END)
                    drawer.focusFirst()
                }

                override fun onDrawerClosed(drawerView: View) = settleClosed()

                // A close that lands while the drawer still slides open ends with no onDrawerClosed.
                override fun onDrawerStateChanged(newState: Int) {
                    val closed = newState == DrawerLayout.STATE_IDLE && !layout.isDrawerVisible(GravityCompat.END)
                    if (closed) settleClosed()
                }
            },
        )
    }

    /** Opens the drawer; [from] gets the focus back when it closes, and closes it at once if it leaves the screen. */
    fun open(from: View) {
        if (!from.isShown) return
        opener = from
        layout.viewTreeObserver.removeOnPreDrawListener(burgerGone)
        layout.viewTreeObserver.addOnPreDrawListener(burgerGone)
        // Added again on every open, so it is the newest callback and runs before the screen's.
        back.remove()
        dispatcher.addCallback(owner, back)
        back.isEnabled = true
        layout.openDrawer(GravityCompat.END)
    }

    /** Closes the drawer, sliding out. */
    fun close() = layout.closeDrawer(GravityCompat.END)

    /** Closes the drawer in this frame, with no slide: nothing of it may show over the screen that comes next. */
    fun closeNow() {
        opener = null
        layout.closeDrawer(GravityCompat.END, false)
        // Also what stops an opening slide still in flight: locking the drawer closed aborts its drag helper's
        // settle, which closeDrawer with no animation leaves running.
        settleClosed()
    }

    private fun settleClosed() {
        layout.viewTreeObserver.removeOnPreDrawListener(burgerGone)
        back.isEnabled = false
        layout.setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED, GravityCompat.END)
        opener?.takeIf { it.isShown }?.takeFocus()
        opener = null
    }
}
