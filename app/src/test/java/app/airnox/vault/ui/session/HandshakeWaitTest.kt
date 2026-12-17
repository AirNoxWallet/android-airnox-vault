package app.airnox.vault.ui.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The rule of the wait for a desktop that forgot this phone, at its boundaries and without a clock. */
class HandshakeWaitTest {

    private val windows = listOf(HandshakeWait.BLE_TOTAL_MS, HandshakeWait.QR_TOTAL_MS)

    @Test
    fun `nothing is offered a millisecond before the window closes, and the offer stands the moment it does`() {
        for (total in windows) {
            assertFalse(HandshakeWait.offers(total - 1, total, progressed = false, canOfferExit = true))
            assertTrue(HandshakeWait.offers(total, total, progressed = false, canOfferExit = true))
            assertTrue(HandshakeWait.offers(total + 60_000, total, progressed = false, canOfferExit = true))
        }
    }

    @Test
    fun `a desktop that answered anything is never offered an exit, however long it has been`() {
        // It found this phone, so it holds the record: neither offer is the right question any more.
        for (total in windows) {
            assertFalse(HandshakeWait.offers(Long.MAX_VALUE, total, progressed = true, canOfferExit = true))
        }
    }

    @Test
    fun `a screen with nowhere to send the user offers nothing`() {
        // The card-free responder, and a card-routed screen with no card to hand back and no dropped link.
        for (total in windows) {
            assertFalse(HandshakeWait.offers(Long.MAX_VALUE, total, progressed = false, canOfferExit = false))
        }
    }

    @Test
    fun `the Bluetooth offer comes after ten seconds, the QR one after twenty`() {
        // The offer does not end the wait: a desktop that connects after it still gets its session.
        assertEquals(10_000L, HandshakeWait.BLE_TOTAL_MS)
        assertEquals(20_000L, HandshakeWait.QR_TOTAL_MS)
    }

    @Test
    fun `the pair-again offer, its two ways out and its hint are four different strings`() {
        val all = setOf(
            HandshakeWait.DESKTOP_NOT_ANSWERING,
            HandshakeWait.PAIR_AGAIN,
            HandshakeWait.KEEP_WAITING,
            HandshakeWait.PAIR_AGAIN_HINT,
        )
        assertEquals(4, all.size)
    }

    @Test
    fun `the dropped link's stop offer shares KEEP_WAITING but not its own two strings`() {
        // Shares KEEP_WAITING with PairAgainOffer on purpose — the same question, "stay a moment longer" —
        // but its own sentence and its own button, never PAIR_AGAIN's (that desktop found this phone).
        val all = setOf(
            HandshakeWait.LINK_LOST_NOT_BACK,
            HandshakeWait.STOP_WAITING,
            HandshakeWait.DESKTOP_NOT_ANSWERING,
            HandshakeWait.PAIR_AGAIN,
        )
        assertEquals(4, all.size)
    }
}
