package app.airnox.vault.ui.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The window's arithmetic, pinned at its edges and at the two accessibility answers that change it. */
class ConfirmDeadlineTest {

    private val total = ConfirmDeadline.DEFAULT_TOTAL_MS

    @Test
    fun `the window opens whole`() {
        assertEquals(total, ConfirmDeadline.remainingMs(0L))
        assertFalse(ConfirmDeadline.expired(0L))
        assertEquals(1f, ConfirmDeadline.fraction(0L), 0f)
        assertEquals(60L, ConfirmDeadline.remainingSeconds(0L))
    }

    @Test
    fun `the default window is one minute`() {
        // Every signing confirm and address verification, in the foreground or not: a minute to read and decide,
        // still under the desktop's 180 s sign deadline with the background open-by minute added.
        assertEquals(60_000L, ConfirmDeadline.DEFAULT_TOTAL_MS)
        assertEquals(60_000L, ConfirmDeadline.windowFor(60_000))
    }

    @Test
    fun `the last tick before the deadline is still open`() {
        val elapsed = total - ConfirmDeadline.TICK_MS
        assertFalse(ConfirmDeadline.expired(elapsed))
        assertEquals(ConfirmDeadline.TICK_MS, ConfirmDeadline.remainingMs(elapsed))
        assertEquals(1L, ConfirmDeadline.remainingSeconds(elapsed))
    }

    @Test
    fun `the deadline moment itself is closed`() {
        assertTrue(ConfirmDeadline.expired(total))
        assertEquals(0L, ConfirmDeadline.remainingMs(total))
        assertEquals(0f, ConfirmDeadline.fraction(total), 0f)
        assertEquals(0L, ConfirmDeadline.remainingSeconds(total))
    }

    @Test
    fun `past the deadline nothing goes negative`() {
        val late = total * 3
        assertTrue(ConfirmDeadline.expired(late))
        assertEquals(0L, ConfirmDeadline.remainingMs(late))
        assertEquals(0f, ConfirmDeadline.fraction(late), 0f)
    }

    @Test
    fun `a partial second still counts as open and rounds up`() {
        // A window with half a second left is open; the line must not read 0:00 while Accept still works.
        val elapsed = total - 500L
        assertFalse(ConfirmDeadline.expired(elapsed))
        assertEquals(1L, ConfirmDeadline.remainingSeconds(elapsed))
    }

    @Test
    fun `a user who asked for longer gets longer`() {
        // TalkBack reads a 64-character digest one glyph at a time. Android asks these users how long they
        // need and this is the answer; ignoring it is a lock-out, not a safety control.
        val twoMinutes = 120_000
        val window = ConfirmDeadline.windowFor(twoMinutes)
        assertEquals(120_000L, window)
        assertTrue(ConfirmDeadline.isBounded(window))
        assertFalse("the default window would already have closed", ConfirmDeadline.expired(60_000L, window))
        assertEquals(60L, ConfirmDeadline.remainingSeconds(60_000L, window))
    }

    @Test
    fun `a user who asked for no timeout gets no deadline`() {
        // The platform's "no timeout" answer. It must become NO deadline rather than a 24-day one: a bar
        // counting down over 24 days says less than no bar at all.
        val window = ConfirmDeadline.windowFor(Int.MAX_VALUE)
        assertFalse(ConfirmDeadline.isBounded(window))
        assertFalse(ConfirmDeadline.expired(Long.MAX_VALUE / 2, window))
    }

    @Test
    fun `the platform can never shorten the window below the default`() {
        // getRecommendedTimeoutMillis returns at least what it was asked for, but a device that answered with less
        // must not be able to cut a signing decision shorter than the app's own figure.
        assertEquals(ConfirmDeadline.DEFAULT_TOTAL_MS, ConfirmDeadline.windowFor(1_000))
        assertEquals(ConfirmDeadline.DEFAULT_TOTAL_MS, ConfirmDeadline.windowFor(0))
    }
}
