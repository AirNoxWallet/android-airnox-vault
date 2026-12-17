package app.airnox.vault.ui.components

import android.app.Dialog
import android.content.Context
import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentDialog
import androidx.annotation.MainThread
import androidx.annotation.VisibleForTesting
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.lifecycleScope
import app.airnox.vault.wallet.VaultSession
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** A sheet or dialog that belongs to the screen under it: one at a time in the whole app, as secure as the
 * screen's window was when it opened, and gone with the screen. Main thread only. */
object ScreenSheet {

    private var shown: Showing? = null

    /** The sheet showing now, if any; for tests. */
    @VisibleForTesting
    val current: Dialog? get() = shown?.dialog

    /** Builds the dialog with [build] and shows it over [anchor]'s screen. [onDismissed] runs exactly once when
     * the dialog is gone, however it went. */
    @MainThread
    fun show(anchor: View, onDismissed: () -> Unit = {}, build: (Context) -> ComponentDialog): Dialog? {
        if (shown != null) return null
        val owner = anchor.findViewTreeLifecycleOwner() ?: return null
        if (!owner.lifecycle.currentState.isAtLeast(Lifecycle.State.INITIALIZED)) return null
        val dialog = build(anchor.context)
        val window = dialog.window ?: return null
        val hostFlags = anchor.context.findActivity()?.window?.attributes?.flags ?: 0
        if (hostFlags and WindowManager.LayoutParams.FLAG_SECURE != 0) {
            window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        }
        val showing = Showing(dialog, owner, onDismissed)
        owner.lifecycle.addObserver(showing.withScreen)
        // A StateFlow replays its value first: the drop leaves the next change, and a close is the lock.
        showing.lock = owner.lifecycleScope.launch {
            VaultSession.opened.drop(1).first { open -> !open }
            dialog.dismiss()
        }
        // Every dismiss stops the dialog, before its first frame too, and a stop destroys the dialog's own lifecycle:
        // the one end no caller's listener replaces. The screen's own end dismisses it, the activity's included.
        dialog.lifecycle.addObserver(showing.withDialog)
        shown = showing
        try {
            dialog.show()
        } catch (failed: RuntimeException) {
            // Not shown, so no dismiss will end it: end it here. A window token gone with its activity is no sheet.
            showing.end()
            if (failed is WindowManager.BadTokenException) return null
            throw failed
        }
        return dialog
    }

    /** Dismisses the sheet showing now, if any: the screen it was opened over has given way to another. */
    @MainThread
    fun end() {
        shown?.dialog?.dismiss()
    }

    /** A shown sheet and the hooks that end it. */
    private class Showing(val dialog: ComponentDialog, val owner: LifecycleOwner, val onDismissed: () -> Unit) {
        var lock: Job? = null

        val withScreen = object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) = dialog.dismiss()
        }

        val withDialog = object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) = end()
        }

        fun end() {
            owner.lifecycle.removeObserver(withScreen)
            dialog.lifecycle.removeObserver(withDialog)
            lock?.cancel()
            if (shown === this) shown = null
            onDismissed()
        }
    }
}
