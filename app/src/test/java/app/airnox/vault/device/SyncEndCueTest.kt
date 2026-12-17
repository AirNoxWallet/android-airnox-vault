package app.airnox.vault.device

import app.airnox.vault.transport.SapSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The "sync finished" cue fires once per session, after the first pump in which the session served the sync's
 * address-book read, and never before it. */
class SyncEndCueTest {

    private var cues = 0
    private val cue = SyncEndCue(SapSession.Transport.BLE) { cues++ }

    @Test
    fun `nothing is cued before the address-book read`() {
        repeat(3) { cue.afterPump { false } }
        assertEquals(0, cues)
        assertFalse(cue.fired)
    }

    @Test
    fun `the first address-book read cues once`() {
        cue.afterPump { false }
        cue.afterPump { true }
        assertEquals(1, cues)
        assertTrue(cue.fired)
    }

    @Test
    fun `later pumps, or a screen rebuilt over the session, do not cue again`() {
        cue.afterPump { true }
        repeat(3) { cue.afterPump { error("not read once the cue has fired") } }
        assertEquals(1, cues)
    }

    @Test
    fun `on NFC nothing is cued, so the phone stays on the reader`() {
        val nfc = SyncEndCue(SapSession.Transport.NFC) { cues++ }
        nfc.afterPump { true }
        assertFalse(nfc.fired)
        assertEquals(0, cues)
    }

    @Test
    fun `every other link cues the end`() {
        for (t in listOf(SapSession.Transport.BLE, SapSession.Transport.QR, SapSession.Transport.LOOPBACK)) {
            SyncEndCue(t) { cues++ }.afterPump { true }
        }
        assertEquals(3, cues)
    }
}
