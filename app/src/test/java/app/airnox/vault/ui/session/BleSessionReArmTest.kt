package app.airnox.vault.ui.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When a BLE session screen may rebuild itself after this phone's Bluetooth was cycled. The radio coming back
 * MUST re-arm, or the screen goes on printing "turn it back on and the desktop can reconnect" over a phone that
 * advertises nothing. */
class BleSessionReArmTest {

    @Test
    fun `the radio coming back re-arms an idle screen`() {
        assertTrue(
            BleSessionReArm.afterRadioReturn(
                radioWentOff = true, radioOn = true, sessionEnded = false, holdsUserState = false,
            ),
        )
    }

    @Test
    fun `a screen whose radio never went is left alone`() {
        // The ordinary case, every recomposition: nothing happened, so nothing is rebuilt.
        assertFalse(
            BleSessionReArm.afterRadioReturn(
                radioWentOff = false, radioOn = true, sessionEnded = false, holdsUserState = false,
            ),
        )
    }

    @Test
    fun `a radio not fully up yet is not the moment`() {
        // TURNING_ON reads as neither off nor on, and a peripheral built then captures a null advertiser and
        // is dead for its whole life. The re-arm waits for the stack, not merely for the toggle.
        assertFalse(
            BleSessionReArm.afterRadioReturn(
                radioWentOff = true, radioOn = false, sessionEnded = false, holdsUserState = false,
            ),
        )
    }

    @Test
    fun `an ended session is not re-armed behind the user`() {
        // The ending is what the user is reading, and it has its own deliberate exit ("Wait for another").
        assertFalse(
            BleSessionReArm.afterRadioReturn(
                radioWentOff = true, radioOn = true, sessionEnded = true, holdsUserState = false,
            ),
        )
    }

    @Test
    fun `state the user still needs outranks the re-arm`() {
        // A held signing request or verification, a recorded decision, a fault, a delivery failure: a rebuild
        // drops every one of them, so the link stays un-armed rather than the answer being thrown away.
        assertFalse(
            BleSessionReArm.afterRadioReturn(
                radioWentOff = true, radioOn = true, sessionEnded = false, holdsUserState = true,
            ),
        )
    }

    @Test
    fun `radio back, notice cleared later`() {
        // The radio returns while a notice is up: refused, and the screen keeps its mark that the radio went. It asks
        // again when the notice clears, and with the radio still on that is the moment to rebuild.
        assertFalse(
            BleSessionReArm.afterRadioReturn(
                radioWentOff = true, radioOn = true, sessionEnded = false, holdsUserState = true,
            ),
        )
        assertTrue(
            BleSessionReArm.afterRadioReturn(
                radioWentOff = true, radioOn = true, sessionEnded = false, holdsUserState = false,
            ),
        )
    }

    @Test
    fun `each thing the user is owed blocks on its own`() {
        // The question is whether the seam's state objects hold anything, not whether they are non-null (they always
        // are). Each contributor is named and pinned to block by itself.
        assertFalse(
            BleSessionReArm.holdsUserState(
                heldQuestion = false, heldFault = false, outcomeNotice = false, deliveryFailed = false,
            ),
        )
        assertTrue(
            BleSessionReArm.holdsUserState(
                heldQuestion = true, heldFault = false, outcomeNotice = false, deliveryFailed = false,
            ),
        )
        assertTrue(
            BleSessionReArm.holdsUserState(
                heldQuestion = false, heldFault = true, outcomeNotice = false, deliveryFailed = false,
            ),
        )
        assertTrue(
            BleSessionReArm.holdsUserState(
                heldQuestion = false, heldFault = false, outcomeNotice = true, deliveryFailed = false,
            ),
        )
        assertTrue(
            BleSessionReArm.holdsUserState(
                heldQuestion = false, heldFault = false, outcomeNotice = false, deliveryFailed = true,
            ),
        )
    }

    @Test
    fun `an idle session holds nothing, so a plain sync re-arms`() {
        // The exact live case: a sync finished, no signature was ever asked for, the radio was cycled.
        val holds = BleSessionReArm.holdsUserState(
            heldQuestion = false, heldFault = false, outcomeNotice = false, deliveryFailed = false,
        )
        assertTrue(
            BleSessionReArm.afterRadioReturn(
                radioWentOff = true, radioOn = true, sessionEnded = false, holdsUserState = holds,
            ),
        )
    }

    @Test
    fun `every blocker alone is enough to refuse`() {
        // Pinned as a matrix so a future edit cannot turn one of them into a soft preference.
        for (ended in listOf(false, true)) {
            for (holds in listOf(false, true)) {
                for (on in listOf(true, false)) {
                    val expected = !ended && !holds && on
                    assertTrue(
                        "ended=$ended holds=$holds on=$on",
                        BleSessionReArm.afterRadioReturn(
                            radioWentOff = true, radioOn = on, sessionEnded = ended,
                            holdsUserState = holds,
                        ) == expected,
                    )
                }
            }
        }
    }

    @Test
    fun `an ended card-free session waits again by itself`() {
        assertTrue(BleSessionReArm.afterSessionEnd(autoRearm = true, canWaitAgain = true, holdsUserState = false))
    }

    @Test
    fun `an ended card-routed session waits again by itself too`() {
        // A phone left on the onboarding sync's ending must become findable without a tap.
        assertTrue(
            BleSessionReArm.afterSessionEnd(
                autoRearm = BleResponderScreen.CardRouted.rearmsAfterEnd, canWaitAgain = true, holdsUserState = false,
            ),
        )
    }

    @Test
    fun `a screen that does not ask is not re-armed`() {
        assertFalse(BleSessionReArm.afterSessionEnd(autoRearm = false, canWaitAgain = true, holdsUserState = false))
    }

    private fun waitAgainCalls(waitsAs: WaitAgainAs): List<String> {
        val calls = mutableListOf<String>()
        BleSessionReArm.waitAgain(
            waitsAs,
            close = { calls += "close" },
            rebuildHere = { calls += "rebuild" },
            handOver = { calls += "handOver" },
        )
        return calls
    }

    @Test
    fun `waiting again as the card-free responder closes the spent endpoint, then hands the link over`() {
        // Closed FIRST: close() stops the dead advertisement and registers the slot release the card-free
        // responder's start() waits on. Nothing is rebuilt under the spent card's shape.
        assertEquals(listOf("close", "handOver"), waitAgainCalls(WaitAgainAs.CardFree))
    }

    @Test
    fun `waiting again as the same shape closes the spent endpoint, then rebuilds here`() {
        assertEquals(listOf("close", "rebuild"), waitAgainCalls(WaitAgainAs.SameShape))
    }

    @Test
    fun `an ending a second session could not serve is left as it is`() {
        // An unpair, a lock on this phone: the manual button is not offered there either.
        assertFalse(BleSessionReArm.afterSessionEnd(autoRearm = true, canWaitAgain = false, holdsUserState = false))
    }

    @Test
    fun `an ending the user still has to read waits for them`() {
        // A recorded decision, a fault, a delivery failure: a rebuild would replace the notice with a spinner.
        assertFalse(BleSessionReArm.afterSessionEnd(autoRearm = true, canWaitAgain = true, holdsUserState = true))
    }

    @Test
    fun `every outcome notice on the card-free screen clears itself`() {
        // Every outcome notice goes after its time: one nobody dismisses must not keep an unattended phone
        // unfindable.
        assertTrue(BleSessionReArm.noticeExpires(autoClear = true, outcomeNotice = true, heldQuestionOrFault = false))
        // Sixty seconds is a chosen value; a test that only asserted "some delay" would let it drift.
        assertEquals(60_000L, BleSessionReArm.NOTICE_MS)
    }

    @Test
    fun `nothing that is not a notice expires`() {
        // Nothing to read: there is nothing to take down.
        assertFalse(BleSessionReArm.noticeExpires(autoClear = true, outcomeNotice = false, heldQuestionOrFault = false))
        // A question or a fault beside the notice still holds the screen: a person has to answer it.
        assertFalse(BleSessionReArm.noticeExpires(autoClear = true, outcomeNotice = true, heldQuestionOrFault = true))
        // The card-routed screen does not auto-clear: its user is standing there, having just scanned.
        assertFalse(BleSessionReArm.noticeExpires(autoClear = false, outcomeNotice = true, heldQuestionOrFault = false))
    }

    @Test
    fun `held facts hold the user exactly when one of them is set`() {
        val none = HeldFacts(heldQuestion = false, heldFault = false, outcomeNotice = false, deliveryFailed = false)
        assertFalse(none.holdsUserState)
        assertTrue(none.copy(heldQuestion = true).holdsUserState)
        assertTrue(none.copy(heldFault = true).holdsUserState)
        assertTrue(none.copy(outcomeNotice = true).holdsUserState)
        assertTrue(none.copy(deliveryFailed = true).holdsUserState)
    }

    @Test
    fun `a cleared receipt lets the ended session re-arm`() {
        // The two rules meet here: while the notice stands holdsUserState is true and afterSessionEnd
        // refuses; once noticeExpires has taken it down the same call says yes.
        val holdingReceipt = BleSessionReArm.holdsUserState(
            heldQuestion = false, heldFault = false, outcomeNotice = true, deliveryFailed = false,
        )
        assertFalse(
            BleSessionReArm.afterSessionEnd(
                autoRearm = true, canWaitAgain = true, holdsUserState = holdingReceipt,
            ),
        )
        val cleared = BleSessionReArm.holdsUserState(
            heldQuestion = false, heldFault = false, outcomeNotice = false, deliveryFailed = false,
        )
        assertTrue(
            BleSessionReArm.afterSessionEnd(
                autoRearm = true, canWaitAgain = true, holdsUserState = cleared,
            ),
        )
    }
}
