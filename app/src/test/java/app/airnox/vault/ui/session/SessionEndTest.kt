package app.airnox.vault.ui.session

import app.airnox.vault.R
import app.airnox.vault.device.StallPhase
import app.airnox.vault.transport.SapSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The two exits a finished session offers. "Sign another" re-opens a session with the same desktop; on a phone
 * the desktop has unpaired, that cannot work, and a control certain to fail is worse than no control: the user
 * taps it, waits, and reads the refusal as a fault of the phone. */
class SessionEndTest {

    @Test
    fun `a desktop that closed the session may be asked for another signature`() {
        val end = SessionEnd.of(SapSession.Phase.CLOSED)
        assertTrue(end.canSignAnother)
        assertEquals(R.string.session_end_closed, end.message)
    }

    @Test
    fun `a close says finished only after the sync's final read, on either link`() {
        // SESSION_CLOSE carries no reason: a desktop that cancelled its sync closes exactly as one that finished it.
        for (signed in listOf(false, true)) {
            assertEquals(R.string.session_end_closed, SessionEnd.of(SapSession.Phase.CLOSED, signed).message)
            assertEquals(SessionEnd.SYNC_FINISHED, SessionEnd.of(SapSession.Phase.CLOSED, signed, true).message)
            for (off in listOf(false, true)) {
                val cancelled = SessionEnd.overBluetooth(SapSession.Phase.CLOSED, off, releasedSignature = signed)
                val synced = SessionEnd.overBluetooth(SapSession.Phase.CLOSED, off, null, signed, syncFinished = true)
                assertEquals(R.string.session_end_closed, cancelled.message)
                assertEquals(SessionEnd.SYNC_FINISHED, synced.message)
                assertTrue(synced.canSignAnother)
            }
        }
    }

    @Test
    fun `a finished sync changes the words of a close and of nothing else`() {
        for (phase in SapSession.Phase.entries) {
            if (phase == SapSession.Phase.CLOSED) continue
            assertEquals("phase $phase", SessionEnd.of(phase), SessionEnd.of(phase, syncFinished = true))
            assertEquals(
                "phase $phase",
                SessionEnd.overBluetooth(phase, bluetoothOff = false),
                SessionEnd.overBluetooth(phase, bluetoothOff = false, syncFinished = true),
            )
        }
    }

    @Test
    fun `an unexpected end still offers another attempt`() {
        // Trying again is exactly the reasonable next move when nobody knows why it stopped.
        for (phase in SapSession.Phase.entries) {
            if (phase == SapSession.Phase.CLOSED || phase == SapSession.Phase.UNPAIRED) continue
            assertTrue("phase $phase should still offer a retry", SessionEnd.of(phase).canSignAnother)
        }
    }

    @Test
    fun `an unpaired desktop offers only the honest exit`() {
        val end = SessionEnd.of(SapSession.Phase.UNPAIRED)
        assertFalse(end.canSignAnother)
        assertEquals(R.string.session_end_unpaired, end.message)
    }

    @Test
    fun `every phase says something, and no two endings share a message`() {
        // A screen that ended in a phase this build forgot must still tell the user something, and two
        // different endings reading identically would hide which one happened.
        val messages = SapSession.Phase.entries.map { SessionEnd.of(it).message }
        assertTrue(messages.all { it != 0 })
        assertEquals("expected exactly the three distinct endings", 3, messages.toSet().size)
    }

    @Test
    fun `the exits are named in one place, and are three different controls`() {
        // The screens find the buttons by these. Over BLE the second exit is not "Sign another": the tap advertises
        // again and then the phone waits.
        val exits = listOf(SessionEnd.SIGN_ANOTHER, SessionEnd.FINISHED, SessionEnd.WAIT_FOR_ANOTHER)
        assertEquals("three exits, three strings", exits.size, exits.toSet().size)
    }

    @Test
    fun `an unexpected QR end after a released signature sends the person to the desktop first`() {
        for (phase in SapSession.Phase.entries) {
            val signed = SessionEnd.of(phase, releasedSignature = true)
            if (phase == SapSession.Phase.CLOSED || phase == SapSession.Phase.UNPAIRED) {
                assertEquals("an authenticated ending keeps its words", SessionEnd.of(phase), signed)
            } else {
                assertEquals("phase $phase", SessionEnd.SIGNED_THEN_LOST, signed.message)
                assertTrue(signed.canSignAnother)
                assertEquals(R.string.session_end_unexpected, SessionEnd.of(phase).message)
            }
        }
    }

    // ── the same rule over BLE, and a different promise ─────────────────────────────────────────────

    @Test
    fun `a BLE session that finished normally may be re-armed`() {
        val end = SessionEnd.overBluetooth(SapSession.Phase.CLOSED, bluetoothOff = false)
        assertTrue(end.canSignAnother)
        assertEquals(R.string.session_end_closed, end.message)
    }

    @Test
    fun `an unpaired desktop is unreachable over BLE too`() {
        // The DECISION is transport-independent, and deliberately so: a desktop that removed this phone
        // cannot be reached by advertising at it any more than by pointing a camera at it. A BLE screen
        // that offered to wait for one would leave the user waiting for something that will never come.
        val end = SessionEnd.overBluetooth(SapSession.Phase.UNPAIRED, bluetoothOff = false)
        assertFalse(end.canSignAnother)
        assertEquals(R.string.session_end_unpaired, end.message)
    }

    @Test
    fun `every BLE ending says something, and no two share a message`() {
        val messages = SapSession.Phase.entries.map { SessionEnd.overBluetooth(it, bluetoothOff = false).message }
        assertTrue(messages.all { it != 0 })
        assertEquals("expected exactly the three distinct endings", 3, messages.toSet().size)
    }

    @Test
    fun `an unexpected BLE end still offers to wait again`() {
        for (phase in SapSession.Phase.entries) {
            if (phase == SapSession.Phase.CLOSED || phase == SapSession.Phase.UNPAIRED) continue
            assertTrue(
                "phase $phase should still offer a re-arm",
                SessionEnd.overBluetooth(phase, bluetoothOff = false).canSignAnother,
            )
            assertTrue(
                "phase $phase should still offer a re-arm with the radio off",
                SessionEnd.overBluetooth(phase, bluetoothOff = true).canSignAnother,
            )
        }
    }

    // ── why a BLE session ended: three endings, and what each is allowed to claim ────────────────────

    @Test
    fun `an unexplained BLE end names the radio only when the radio is the reason`() {
        // The whole point of the split. One of these two the phone KNOWS (its own adapter reported it); the
        // other it can only guess at, and the wording has to reflect which is which.
        val offHere = SessionEnd.overBluetooth(SapSession.Phase.FAILED, bluetoothOff = true)
        val unreachable = SessionEnd.overBluetooth(SapSession.Phase.FAILED, bluetoothOff = false)
        assertEquals(SessionEnd.BLUETOOTH_OFF_HERE, offHere.message)
        assertEquals(SessionEnd.DESKTOP_UNREACHABLE, unreachable.message)
        assertTrue("the two unexplained endings must not read the same", offHere.message != unreachable.message)
    }

    @Test
    fun `an authenticated ending is not overruled by the local radio`() {
        // CLOSED and UNPAIRED came from the desktop sealed by the session keys.
        for (phase in listOf(SapSession.Phase.CLOSED, SapSession.Phase.UNPAIRED)) {
            assertEquals(
                "phase $phase must read the same whatever this phone's radio is doing",
                SessionEnd.overBluetooth(phase, bluetoothOff = false),
                SessionEnd.overBluetooth(phase, bluetoothOff = true),
            )
        }
    }

    @Test
    fun `an unexplained BLE end after a released signature sends the person to the desktop first`() {
        for (stall in listOf(StallPhase.BLE_LINK_SILENT, StallPhase.BLE_DROPPED, null)) {
            for (off in listOf(false, true)) {
                val end = SessionEnd.overBluetooth(SapSession.Phase.FAILED, off, stall, releasedSignature = true)
                assertEquals("stall $stall, radio off $off", SessionEnd.SIGNED_THEN_LOST, end.message)
                assertTrue(end.canSignAnother)
            }
        }
        assertEquals(
            "a desktop that asked for nothing more is said as such",
            SessionEnd.IDLE_ENDED,
            SessionEnd.overBluetooth(SapSession.Phase.FAILED, false, StallPhase.BLE_SESSION_IDLE, true).message,
        )
        for (phase in listOf(SapSession.Phase.CLOSED, SapSession.Phase.UNPAIRED)) {
            assertEquals(
                "an authenticated ending keeps its words",
                SessionEnd.overBluetooth(phase, bluetoothOff = false),
                SessionEnd.overBluetooth(phase, bluetoothOff = false, releasedSignature = true),
            )
        }
    }

    @Test
    fun `a BLE session ended for asking nothing says so, and every other stall keeps its ending`() {
        val idle = SessionEnd.overBluetooth(SapSession.Phase.FAILED, bluetoothOff = false, StallPhase.BLE_SESSION_IDLE)
        assertEquals(SessionEnd.IDLE_ENDED, idle.message)
        assertTrue(idle.canSignAnother)
        for (phase in listOf(StallPhase.BLE_LINK_SILENT, StallPhase.BLE_DROPPED, null)) {
            assertEquals(
                SessionEnd.DESKTOP_UNREACHABLE,
                SessionEnd.overBluetooth(SapSession.Phase.FAILED, bluetoothOff = false, phase).message,
            )
        }
        assertEquals(
            R.string.session_end_closed,
            SessionEnd.overBluetooth(SapSession.Phase.CLOSED, bluetoothOff = false, StallPhase.BLE_SESSION_IDLE).message,
        )
    }

    @Test
    fun `a signature of the session before is warned of unless the new ending says the same`() {
        assertTrue("running, opening or refused", SessionEnd.warnsOfTheSessionBefore(true, null))
        assertFalse("nothing left before", SessionEnd.warnsOfTheSessionBefore(false, null))
        val lost = SessionEnd.of(SapSession.Phase.FAILED, releasedSignature = true)
        assertFalse("the ending says it itself", SessionEnd.warnsOfTheSessionBefore(true, lost))
        for (phase in listOf(SapSession.Phase.CLOSED, SapSession.Phase.UNPAIRED)) {
            val ending = SessionEnd.of(phase, releasedSignature = true)
            assertTrue("$phase tells nothing of it", SessionEnd.warnsOfTheSessionBefore(true, ending))
            assertFalse("$phase, nothing left before", SessionEnd.warnsOfTheSessionBefore(false, ending))
        }
    }
}
