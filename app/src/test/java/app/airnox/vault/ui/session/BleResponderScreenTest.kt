package app.airnox.vault.ui.session

import app.airnox.vault.ui.components.HelpTopic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The two responder screens differ in three things and must differ in all three together. */
class BleResponderScreenTest {

    @Test
    fun `each screen names itself`() {
        assertNotEquals(BleResponderScreen.CardRouted.title, BleResponderScreen.CardFree.title)
    }

    @Test
    fun `both screens wait again by themselves once a session ends`() {
        // A card-routed screen arms itself again after it ends: it would otherwise go on advertising the spent card's
        // shape, which no later desktop listens for.
        assertTrue(BleResponderScreen.CardRouted.rearmsAfterEnd)
        assertTrue(BleResponderScreen.CardFree.rearmsAfterEnd)
    }

    @Test
    fun `an ended card-routed session waits again as the card-free responder, never under its spent card`() {
        // The card's shape is answerable only while that card is on the desktop's screen; a Sync or sign window
        // opened later listens for the scheduled shape, which only the card-free responder airs.
        assertEquals(WaitAgainAs.CardFree, BleResponderScreen.CardRouted.waitsAgainAs)
    }

    @Test
    fun `the card-free screen waits again as itself`() {
        assertEquals(WaitAgainAs.SameShape, BleResponderScreen.CardFree.waitsAgainAs)
    }

    @Test
    fun `only the card-free screen lets a broadcast receipt clear itself`() {
        // Someone standing over a card-routed screen reads the hash off it; the notice waits for them, and the
        // screen waits again only once it is gone.
        assertFalse(BleResponderScreen.CardRouted.clearsNotices)
        assertTrue(BleResponderScreen.CardFree.clearsNotices)
    }

    @Test
    fun `the waiting STATUS LINE is each screen's own too`() {
        // The line above the hint differs as well: the card-routed screen is finishing an
        // onboarding it was scanned into, the card-free one stands open for any paired desktop and has no
        // onboarding to finish.
        assertNotEquals(
            BleResponderScreen.CardRouted.waitingLine,
            BleResponderScreen.CardFree.waitingLine,
        )
    }

    @Test
    fun `the waiting copy is each screen's own`() {
        assertNotEquals(
            BleResponderScreen.CardRouted.waitingHint,
            BleResponderScreen.CardFree.waitingHint,
        )
    }

    @Test
    fun `only the card-free screen keeps its why in a help topic`() {
        // Its short hint leaves the why to the topic (nothing to scan, no need to stay, the rotating name); the
        // card-routed screen, entered for one sync, says all it needs in its hint.
        assertEquals(HelpTopic.FINDABLE, BleResponderScreen.CardFree.help)
        assertNull(BleResponderScreen.CardRouted.help)
    }

    @Test
    fun `only the card-routed screen can offer to pair again`() {
        // It was scanned from a card, so it can offer to pair again. The card-free screen has no card, and waiting
        // for a desktop that may never come is what it is for.
        assertTrue(BleResponderScreen.CardRouted.offersPairAgain)
        assertFalse(BleResponderScreen.CardFree.offersPairAgain)
    }

    @Test
    fun `no two of a screen's three strings are the same one`() {
        // One value must not stand in for another: a screen whose title, hint and line collapsed onto one resource
        // would pass every rule above.
        for (screen in BleResponderScreen.entries) {
            val all = listOf(screen.title, screen.waitingHint, screen.waitingLine)
            assertEquals("$screen reuses a string for two different jobs", all.size, all.toSet().size)
        }
    }
}
