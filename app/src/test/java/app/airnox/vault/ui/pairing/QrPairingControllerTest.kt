package app.airnox.vault.ui.pairing

import app.airnox.vault.device.PairingHandshake
import app.airnox.vault.device.RetiredDriverFence
import app.airnox.vault.device.SapPairingDriver
import app.airnox.vault.diag.RecordingSteps
import app.airnox.vault.transport.QrCarousel
import app.airnox.vault.transport.QrFrameEncoder
import app.airnox.vault.transport.QrLink
import app.airnox.vault.transport.QrSymbol
import app.airnox.vault.transport.SapPairingSession
import app.airnox.vault.transport.SapQrCodec
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The responder's QR turn machine against a scripted handshake and a fake link. */
class QrPairingControllerTest {

    /** A handshake whose phases the test scripts: each pump() steps to the next scripted phase. */
    private class ScriptedHandshake(vararg script: SapPairingSession.Phase) : PairingHandshake {
        private val steps = script.toMutableList()
        var current = SapPairingSession.Phase.AWAITING_INIT
        var pumps = 0
        var closed = false
        var confirmedAs: String? = null
        var rejected = false
        var fail: SapPairingDriver.Outcome? = null
        var confirmFault: Throwable? = null
        var faultAfterSpend = true
        var retryFault: Throwable? = null
        var retryAnswer: SapPairingDriver.Outcome = SapPairingDriver.Outcome.Paired("id")
        var retries = 0

        /** The endpoint was closed: every read is refused, as the native handle refuses it. */
        var gone = false

        private fun open() {
            if (gone) throw IllegalStateException("pairing session handle is not open")
        }

        override fun pump(): Int {
            open()
            pumps++
            if (steps.isNotEmpty()) current = steps.removeAt(0)
            return 1
        }
        override fun phase(): SapPairingSession.Phase = current.also { open() }
        override fun sas(): String? {
            open()
            return if (current == SapPairingSession.Phase.AWAITING_USER_CONFIRM) "7Q3XK" else null
        }
        override fun failure(): SapPairingDriver.Outcome? = fail.also { open() }
        override suspend fun confirm(peerName: String): SapPairingDriver.Outcome {
            confirmedAs = peerName
            confirmFault?.let { fault ->
                if (faultAfterSpend) current = SapPairingSession.Phase.PAIRED
                throw fault
            }
            current = SapPairingSession.Phase.PAIRED
            return SapPairingDriver.Outcome.Paired("id")
        }
        override suspend fun retryPersist(peerName: String): SapPairingDriver.Outcome {
            retries++
            retryFault?.let { throw it }
            return retryAnswer
        }
        override fun reject(): SapPairingDriver.Outcome {
            rejected = true
            current = SapPairingSession.Phase.FAILED
            return SapPairingDriver.Outcome.RejectedByUser
        }
        // Mirrors the real gate: a static exists only once the endpoint says PAIRED.
        override fun pinnedPeerStatic(): ByteArray? =
            if (phase() == SapPairingSession.Phase.PAIRED) ByteArray(32) { 0x5a } else null

        override fun close() { closed = true }
    }

    /** A link whose pump reports what the test queued, and whose carousel the test fills. Like the native link it
     * refuses every touch once detached or closed ([gone]); [onPump] runs inside a pump, before that refusal. */
    private class FakeLink : QrLink {
        var attached = false
        var gone = false
        var deliverNext = false
        var carousel: List<ByteArray> = emptyList()
        val ingested = mutableListOf<ByteArray>()
        var cleared = 0
        var pumps = 0
        var onPump: () -> Unit = {}

        private fun open() {
            if (gone) throw IllegalStateException("pairing session handle is not open")
            if (!attached) throw IllegalStateException("no QR driver is attached")
        }

        override fun attachQr() { attached = true }
        override fun detachQr() { attached = false }
        override fun pumpQr(): Boolean {
            pumps++
            onPump()
            open()
            val d = deliverNext
            deliverNext = false
            return d
        }
        override fun ingestQr(frame: ByteArray) { open(); ingested += frame }
        override fun qrCarousel(): List<ByteArray> = carousel.also { open() }
        override fun clearQrCarousel() { open(); cleared++; carousel = emptyList() }
    }

    private object StubEncoder : QrFrameEncoder {
        override fun encode(frame: ByteArray, ecc: SapQrCodec.Ecc, form: SapQrCodec.FrameText): QrSymbol =
            QrSymbol(21, ByteArray(21 * 21))
    }

    private fun controller(h: PairingHandshake, l: QrLink, fence: RetiredDriverFence = RetiredDriverFence()) =
        QrPairingController(h, l, SapQrCodec.Ecc.M, QrCarousel(StubEncoder), log = {}, nowMs = { 0L }, fence = fence)

    /** What a lock's close of the driver leaves: the fence retired first, then the endpoint and its link gone. */
    private fun closeUnder(fence: RetiredDriverFence, h: ScriptedHandshake, l: FakeLink) {
        fence.retire()
        h.gone = true
        l.gone = true
    }

    @Test
    fun `a desktop that consumes nothing for the limit stops the pairing, once`() {
        var now = 0L
        var told = 0
        val c = QrPairingController(
            ScriptedHandshake(), FakeLink(), SapQrCodec.Ecc.M, QrCarousel(StubEncoder), log = {},
            nowMs = { now }, onStalled = { told++ },
        )
        c.start()
        now = 179_999L
        assertFalse(c.tick())
        assertFalse(c.stalled)
        now = 180_000L
        assertFalse(c.tick())
        assertTrue(c.stalled)
        now = 900_000L
        c.tick()
        assertEquals(1, told)
    }

    @Test
    fun `a consumed pairing message restarts the window`() {
        var now = 0L
        val link = FakeLink()
        val c = QrPairingController(
            ScriptedHandshake(SapPairingSession.Phase.AWAITING_CONFIRM), link, SapQrCodec.Ecc.M,
            QrCarousel(StubEncoder), log = {}, nowMs = { now },
        )
        c.start()
        now = 170_000L
        link.deliverNext = true
        c.tick()
        now = 349_999L
        c.tick()
        assertFalse("PAIR_INIT at 170 s restarted the window", c.stalled)
        now = 350_000L
        c.tick()
        assertTrue(c.stalled)
    }

    private fun atCompare(fault: Throwable, afterSpend: Boolean = true) = ScriptedHandshake().apply {
        current = SapPairingSession.Phase.AWAITING_USER_CONFIRM
        confirmFault = fault
        faultAfterSpend = afterSpend
    }

    @Test
    fun `a confirm that throws with the endpoint spent offers the save again, one that throws before it does not`() =
        kotlinx.coroutines.runBlocking {
            val early = controller(atCompare(java.io.IOException("refused"), afterSpend = false), FakeLink())
            assertTrue(runCatching { early.confirm("desk") }.exceptionOrNull() is java.io.IOException)
            assertFalse("nothing was spent, so nothing waits to be saved", early.recordPending)

            val spent = controller(atCompare(java.io.IOException("seal")), FakeLink())
            assertTrue("the throw still reaches the caller", runCatching { spent.confirm("desk") }.isFailure)
            assertTrue("the spent endpoint is kept for another save", spent.recordPending)
        }

    @Test
    fun `trying the save again re-drives the record, and a second failure keeps the offer`() =
        kotlinx.coroutines.runBlocking {
            val h = atCompare(java.io.IOException("seal"))
            val c = controller(h, FakeLink())
            runCatching { c.confirm("desk") }

            h.retryFault = java.io.IOException("again")
            assertTrue(runCatching { c.retrySave("desk") }.exceptionOrNull() is java.io.IOException)
            assertTrue("a second failure keeps the offer", c.recordPending)

            h.retryFault = null
            assertEquals(SapPairingDriver.Outcome.Paired("id"), c.retrySave("desk"))
            assertFalse("a landed record ends the offer", c.recordPending)
            assertEquals(2, h.retries)
        }

    @Test
    fun `a save tried again that is answered without a record keeps the offer`() = kotlinx.coroutines.runBlocking {
        val h = atCompare(java.io.IOException("seal"))
        val c = controller(h, FakeLink())
        runCatching { c.confirm("desk") }

        h.retryAnswer = SapPairingDriver.Outcome.NotAtCompareStep
        assertEquals(SapPairingDriver.Outcome.NotAtCompareStep, c.retrySave("desk"))
        assertTrue("only a landed record ends the offer", c.recordPending)
    }

    @Test
    fun `scan to show flips ONLY on the accepted PAIR_INIT, never on a delivered frame`() {
        val h = ScriptedHandshake(SapPairingSession.Phase.AWAITING_INIT, SapPairingSession.Phase.AWAITING_CONFIRM)
        val l = FakeLink()
        val c = controller(h, l)
        c.start()
        assertTrue(l.attached)
        assertEquals(QrPairingController.Turn.SCAN, c.turn)

        // A frame lands but the handshake stays AWAITING_INIT (a stranger's frame the endpoint dropped):
        // still scanning.
        l.deliverNext = true
        assertFalse(c.tick())
        assertEquals(1, h.pumps)
        assertEquals(QrPairingController.Turn.SCAN, c.turn)

        // No frame this tick: no pump, no flip.
        assertFalse(c.tick())
        assertEquals(1, h.pumps)

        // The accepted PAIR_INIT: the phase advances and the turn flips to SHOW.
        l.deliverNext = true
        assertFalse(c.tick())
        assertEquals(QrPairingController.Turn.SHOW, c.turn)
        assertEquals(2, c.delivered)
    }

    @Test
    fun `show animates the link carousel and only the user flips back to scan`() {
        val h = ScriptedHandshake(SapPairingSession.Phase.AWAITING_CONFIRM)
        val l = FakeLink()
        val c = controller(h, l)
        c.start()
        l.deliverNext = true
        c.tick() // -> SHOW
        assertNull(c.symbol) // nothing drained yet
        l.carousel = listOf(byteArrayOf(1), byteArrayOf(2))
        c.tick()
        assertNotNull(c.symbol)
        // Frames decoded during SHOW are NOT fed in (the camera is off; a late frame must not sneak in).
        c.ingest(byteArrayOf(9))
        assertTrue(l.ingested.isEmpty())
        // Many ticks: still SHOW, whatever the link delivers (nothing is scanned in this turn).
        repeat(5) { c.tick() }
        assertEquals(QrPairingController.Turn.SHOW, c.turn)

        c.flipToScan()
        assertEquals(QrPairingController.Turn.SCAN, c.turn)
        assertNull(c.symbol)
        assertEquals(1, l.cleared)
        c.ingest(byteArrayOf(9))
        assertEquals(1, l.ingested.size)

        // The phase is still AWAITING_CONFIRM while the user scans for the desktop's reply.
        repeat(3) { assertFalse(c.tick()) }
        l.deliverNext = true
        assertFalse(c.tick())
        assertEquals(QrPairingController.Turn.SCAN, c.turn)
    }

    @Test
    fun `the SAS ends the second scan and clears the carousel`() {
        val h = ScriptedHandshake(
            SapPairingSession.Phase.AWAITING_CONFIRM,
            SapPairingSession.Phase.AWAITING_USER_CONFIRM,
        )
        val l = FakeLink()
        val c = controller(h, l)
        c.start()
        l.deliverNext = true
        c.tick() // -> SHOW
        c.flipToScan()
        l.deliverNext = true
        assertTrue(c.tick()) // PAIR_CONFIRM in -> the SAS
        assertTrue(c.sasReady)
        assertEquals("7Q3XK", c.sas())
        assertTrue(l.cleared >= 2)

        runBlocking { assertEquals(SapPairingDriver.Outcome.Paired("id"), c.confirm("My desk")) }
        assertEquals("My desk", h.confirmedAs)
        c.close()
        assertTrue(h.closed)
        assertFalse(l.attached)
    }

    @Test
    fun `a failed handshake stops the machine and surfaces the outcome`() {
        val h = ScriptedHandshake(SapPairingSession.Phase.FAILED)
        h.fail = SapPairingDriver.Outcome.MitmDetected
        val l = FakeLink()
        val log = RecordingSteps()
        val c = QrPairingController(h, l, SapQrCodec.Ecc.M, QrCarousel(StubEncoder), log = log, nowMs = { 0L })
        c.start()
        l.deliverNext = true
        assertFalse(c.tick())
        assertEquals(SapPairingDriver.Outcome.MitmDetected, c.failure)
        assertEquals(listOf("handshake failed: MitmDetected"), log.faults)
        // Further ticks are inert — no more pumps on a spent endpoint.
        l.deliverNext = true
        assertFalse(c.tick())
        assertEquals(1, h.pumps)
    }

    @Test
    fun `reject abandons without recording`() {
        val h = ScriptedHandshake(
            SapPairingSession.Phase.AWAITING_CONFIRM,
            SapPairingSession.Phase.AWAITING_USER_CONFIRM,
        )
        val l = FakeLink()
        val c = controller(h, l)
        c.start()
        l.deliverNext = true
        c.tick()
        c.flipToScan()
        l.deliverNext = true
        c.tick()
        assertEquals(SapPairingDriver.Outcome.RejectedByUser, c.reject())
        assertTrue(h.rejected)
        assertNull(h.confirmedAs)
    }

    @Test
    fun `a pairing closed under the showing screen ends it without another touch of the closed endpoint`() {
        val fence = RetiredDriverFence()
        val h = ScriptedHandshake(SapPairingSession.Phase.AWAITING_CONFIRM)
        val l = FakeLink()
        val c = controller(h, l, fence)
        c.start()
        l.deliverNext = true
        c.tick() // -> SHOW
        l.carousel = listOf(byteArrayOf(1))
        c.tick()
        assertNotNull(c.symbol)

        closeUnder(fence, h, l)
        val pumps = l.pumps
        assertFalse("a closed pairing is never the code", c.tick())
        assertTrue(c.closedUnder)
        assertEquals("the closed link was not touched", pumps, l.pumps)
        assertNull("nothing is left on screen for a desktop to film", c.symbol)
        assertEquals(QrPairingController.Turn.SCAN, c.turn)
        assertNull("no handshake failure is made up for it", c.failure)
        c.ingest(byteArrayOf(9))
        assertTrue("a late camera frame reaches nothing", l.ingested.isEmpty())
        assertNull("and no code is read from it", c.sas())
        assertFalse(c.tick())
        assertEquals(pumps, l.pumps)
    }

    @Test
    fun `a close that lands inside the tick is a stand-down, and a refusal with nothing closed still throws`() {
        val fence = RetiredDriverFence()
        val h = ScriptedHandshake()
        val l = FakeLink()
        val c = controller(h, l, fence)
        c.start()
        l.onPump = { closeUnder(fence, h, l) } // the lock's close wins the race with a tick already past the check
        assertFalse(c.tick())
        assertTrue(c.closedUnder)

        val bare = FakeLink()
        val other = controller(ScriptedHandshake(), bare)
        other.start()
        bare.gone = true
        assertTrue(
            "a refusal the fence did not expect is a fault, not a stand-down",
            runCatching { other.tick() }.exceptionOrNull() is IllegalStateException,
        )
        assertFalse(other.closedUnder)
    }

    @Test
    fun `the screen's own close retires first, so a tick or a frame due before the screen goes touches nothing`() {
        val h = ScriptedHandshake()
        val l = FakeLink()
        val c = controller(h, l) // a fence only the controller's own close retires
        c.start()
        c.close()
        assertTrue(h.closed)
        assertFalse(l.attached)

        assertFalse(c.tick())
        assertTrue(c.closedUnder)
        assertEquals("the detached link was not pumped", 0, l.pumps)
        c.ingest(byteArrayOf(9))
        assertTrue(l.ingested.isEmpty())
    }

    @Test
    fun `a close between the tick that reached the code and its read ends the screen there`() {
        val fence = RetiredDriverFence()
        val h = ScriptedHandshake(SapPairingSession.Phase.AWAITING_USER_CONFIRM)
        val l = FakeLink()
        val c = controller(h, l, fence)
        c.start()
        assertNull("no code before the compare step", c.sas())
        assertFalse("and that is no stand-down", c.closedUnder)
        l.deliverNext = true
        assertTrue(c.tick()) // PAIR_CONFIRM in: the code is ready, and the screen's loop stops here

        closeUnder(fence, h, l)
        assertNull("a closed pairing gives no code to compare", c.sas())
        assertTrue("and its screen stands down instead of standing still", c.closedUnder)
    }
}
