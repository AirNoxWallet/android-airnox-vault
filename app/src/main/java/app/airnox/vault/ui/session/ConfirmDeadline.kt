package app.airnox.vault.ui.session

import androidx.annotation.StringRes
import app.airnox.vault.R

/** How long a held request stays answerable before the device answers for the user. That answer is always the safe
 * one, the same as the screen's cancel, and never silence. */
object ConfirmDeadline {
    /** The window a user who has expressed no preference gets. */
    const val DEFAULT_TOTAL_MS: Long = 60_000L

    /** How often the line below is repainted. The expiry itself is decided from the clock, not from ticks. */
    const val TICK_MS: Long = 1_000L

    /** Milliseconds still answerable, clamped into the window. */
    fun remainingMs(elapsedMs: Long, totalMs: Long = DEFAULT_TOTAL_MS): Long =
        (totalMs - elapsedMs).coerceIn(0L, totalMs)

    /** True from the moment the window closes. A window of [Long.MAX_VALUE] never does. */
    fun expired(elapsedMs: Long, totalMs: Long = DEFAULT_TOTAL_MS): Boolean = elapsedMs >= totalMs

    /** The share of the window still open, for the bar: 1.0 at the start, 0.0 at the deadline. */
    fun fraction(elapsedMs: Long, totalMs: Long = DEFAULT_TOTAL_MS): Float =
        if (totalMs <= 0L) 0f else remainingMs(elapsedMs, totalMs).toFloat() / totalMs.toFloat()

    /** What happens at zero on a signing confirm. */
    @StringRes
    val AUTO_DECLINES: Int = R.string.session_auto_declines

    /** What happens at zero on an address verification: the same as its Cancel, so the desktop can ask again. */
    @StringRes
    val AUTO_CANCELS: Int = R.string.session_auto_cancels

    /** Whole seconds still answerable, rounded UP: a window with 500 ms left is still open, and showing `0:00` on
     * an open window would say it is already gone. */
    fun remainingSeconds(elapsedMs: Long, totalMs: Long = DEFAULT_TOTAL_MS): Long =
        (remainingMs(elapsedMs, totalMs) + TICK_MS - 1) / TICK_MS

    /** The window this device will actually use, given what Android says this user needs. */
    fun windowFor(recommendedMs: Int): Long =
        if (recommendedMs == Int.MAX_VALUE) Long.MAX_VALUE else recommendedMs.toLong().coerceAtLeast(DEFAULT_TOTAL_MS)

    /** Whether a window is one the user can be shown a countdown for at all. */
    fun isBounded(totalMs: Long): Boolean = totalMs != Long.MAX_VALUE
}
