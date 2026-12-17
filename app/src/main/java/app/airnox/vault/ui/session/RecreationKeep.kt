package app.airnox.vault.ui.session

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Handler
import android.os.Looper

/** What a responder screen keeps across its activity's recreation: a value is parked in its slot and claimed under
 * the same key. Another key, a second park or [CLAIM_MS] without a claim releases it. */
internal class RecreationKeep(
    // Runs the block after the delay on the main thread, and returns what cancels it.
    private val schedule: (delayMs: Long, block: () -> Unit) -> () -> Unit,
) {
    private class Parked(val key: Any, val value: Any, val release: () -> Unit) {
        var cancelExpiry: () -> Unit = {}
    }

    private val parked = HashMap<String, Parked>()

    /** Keep [value] in [slot] under [key] until it is claimed or [CLAIM_MS] passes; [release] ends it. */
    fun park(slot: String, key: Any, value: Any, release: () -> Unit) {
        parked.remove(slot)?.let { it.cancelExpiry(); it.release() }
        val entry = Parked(key, value, release)
        parked[slot] = entry
        entry.cancelExpiry = schedule(CLAIM_MS) {
            if (parked[slot] === entry) {
                parked.remove(slot)
                entry.release()
            }
        }
    }

    /** A screen's dispose: [value] is parked when its activity is [changingConfigurations], released at once
     * otherwise (a screen left for good, or a key change that builds a new value). */
    fun letGo(changingConfigurations: Boolean, slot: String, key: Any, value: Any, release: () -> Unit) {
        if (changingConfigurations) park(slot, key, value, release) else release()
    }

    /** The value parked in [slot] under [key], taken out; null, with anything parked there released, otherwise. */
    @Suppress("UNCHECKED_CAST")
    fun <T : Any> claim(slot: String, key: Any): T? {
        val entry = parked.remove(slot) ?: return null
        entry.cancelExpiry()
        if (entry.key == key) return entry.value as T
        entry.release()
        return null
    }

    /** Releases everything parked; for tests only. */
    internal fun releaseAllForTest() {
        val all = parked.values.toList()
        parked.clear()
        all.forEach { it.cancelExpiry(); it.release() }
    }

    companion object {
        /** How long a parked value waits for the rebuilt screen; a recreation composes it within a frame or two. */
        const val CLAIM_MS = 5_000L

        val main: RecreationKeep by lazy {
            val handler = Handler(Looper.getMainLooper())
            RecreationKeep { delayMs, block ->
                val run = Runnable(block)
                handler.postDelayed(run, delayMs)
                return@RecreationKeep { handler.removeCallbacks(run) }
            }
        }
    }
}

/** The activity behind a composition's context, whose `isChangingConfigurations` a dispose reads; null outside one. */
internal tailrec fun Context.hostActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.hostActivity()
    else -> null
}
