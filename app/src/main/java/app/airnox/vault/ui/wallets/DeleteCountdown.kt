package app.airnox.vault.ui.wallets

import androidx.annotation.StringRes
import app.airnox.vault.R

/** The wait before "Delete" can be pressed: ten seconds in which the button says what it will do and refuses to.
 * Deleting a wallet removes its seed from the only device holding it, so the wait breaks the reflex that opened
 * the dialog. Measured over ELAPSED time, testable without waiting, and never restarted by a recomposition. */
object DeleteCountdown {

    /** How long the destructive button stays disabled. */
    const val TOTAL_MS: Long = 10_000L

    /** How often the label is repainted; the unlock itself is decided from elapsed time, not from ticks. */
    const val TICK_MS: Long = 1_000L

    /** Whole seconds still to wait, rounded UP — 500 ms left is still a wait, and `0` would say it is over. */
    fun remainingSeconds(elapsedMs: Long): Int {
        val remaining = (TOTAL_MS - elapsedMs).coerceIn(0L, TOTAL_MS)
        return ((remaining + TICK_MS - 1) / TICK_MS).toInt()
    }

    /** Whether the destructive button may be pressed yet. */
    fun unlocked(elapsedMs: Long): Boolean = elapsedMs >= TOTAL_MS

    /** The destructive action's name, so the screen and its test cannot disagree about it. */
    @StringRes
    val DELETE: Int = R.string.wallets_delete

    /** The same button while it still refuses, counting down. Takes the seconds still to wait. */
    @StringRes
    val DELETE_WAITING: Int = R.string.wallets_delete_waiting

    /** The safe way out, always live. */
    @StringRes
    val KEEP: Int = R.string.wallets_keep
}
