package app.airnox.vault.ui.components

import android.view.Window
import android.view.WindowManager
import androidx.annotation.MainThread
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import java.util.WeakHashMap

/** FLAG_SECURE for as long as a screen that shows or takes a secret exists. The holds are counted per window, so
 * two such screens that overlap never clear it early. */
class SecureWindow private constructor(private val window: Window) : DefaultLifecycleObserver {

    private var held = false

    override fun onCreate(owner: LifecycleOwner) {
        if (held) return
        held = true
        acquire(window)
    }

    override fun onDestroy(owner: LifecycleOwner) {
        owner.lifecycle.removeObserver(this)
        if (!held) return
        held = false
        release(window)
    }

    companion object {
        private val holds = WeakHashMap<Window, Int>()

        /** Holds FLAG_SECURE on [window] from [owner]'s creation (now, if it is already created) to its destruction. */
        @MainThread
        fun hold(owner: LifecycleOwner, window: Window) {
            owner.lifecycle.addObserver(SecureWindow(window))
        }

        /** Adds a hold on [window], setting FLAG_SECURE with the first. */
        @MainThread
        fun acquire(window: Window) {
            val count = holds[window] ?: 0
            if (count == 0) {
                window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
            }
            holds[window] = count + 1
        }

        /** Drops a hold on [window], clearing FLAG_SECURE with the last; a window with no hold is left alone. */
        @MainThread
        fun release(window: Window) {
            val count = holds[window] ?: return
            if (count > 1) {
                holds[window] = count - 1
                return
            }
            holds.remove(window)
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }

        /** The holds on [window] now; for tests. */
        @MainThread
        fun holdsOn(window: Window): Int = holds[window] ?: 0
    }
}
