package app.airnox.vault.ui.wallets

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The wait before a wallet can be deleted. Deleting removes the seed from the only device that holds it, so the
 * wait exists to break the reflex that answers a dialog with the same tap that opened it. What it must never do is
 * unlock EARLY — the rounding below is the whole risk, and it rounds the safe way. */
class DeleteCountdownTest {

    @Test
    fun `the button is locked for the whole window and live at the end of it`() {
        assertFalse(DeleteCountdown.unlocked(0))
        assertFalse(DeleteCountdown.unlocked(DeleteCountdown.TOTAL_MS - 1))
        assertTrue(DeleteCountdown.unlocked(DeleteCountdown.TOTAL_MS))
        assertTrue(DeleteCountdown.unlocked(DeleteCountdown.TOTAL_MS + 5_000))
    }

    @Test
    fun `the seconds round up, so the label never says zero on a locked button`() {
        // A label reading `Delete (0)` beside a button that refuses the press is the screen contradicting
        // itself. Half a second left is still a wait.
        assertEquals(10, DeleteCountdown.remainingSeconds(0))
        assertEquals(10, DeleteCountdown.remainingSeconds(1))
        assertEquals(9, DeleteCountdown.remainingSeconds(1_000))
        assertEquals(1, DeleteCountdown.remainingSeconds(DeleteCountdown.TOTAL_MS - 1))
        assertEquals(0, DeleteCountdown.remainingSeconds(DeleteCountdown.TOTAL_MS))
    }

    // The countdown of the delete button. Its wording is the dialog's, from resources.

    @Test
    fun `a clock that went backwards does not unlock the button`() {
        // Elapsed time is computed by the screen; a negative reading is a bug elsewhere, and the safe
        // reading of it is "no time has passed", never "the wait is over".
        assertFalse(DeleteCountdown.unlocked(-1))
        assertFalse(DeleteCountdown.unlocked(-60_000))
        assertEquals(10, DeleteCountdown.remainingSeconds(-60_000))
    }
}
