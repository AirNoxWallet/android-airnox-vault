package app.airnox.vault.ui.session

import app.airnox.vault.crypto.HardwareEnvelopeLockedException
import app.airnox.vault.device.OutboundFlush
import app.airnox.vault.device.RetiredDriverFence
import app.airnox.vault.device.SigningSeam
import app.airnox.vault.device.StallPhase
import app.airnox.vault.device.VerifySeam
import app.airnox.vault.diag.RecordingSteps
import app.airnox.vault.journal.JournalOutcome
import app.airnox.vault.journal.RecordingJournalSink
import app.airnox.vault.transport.QrCarousel
import app.airnox.vault.transport.QrFrameEncoder
import app.airnox.vault.transport.QrLink
import app.airnox.vault.transport.QrSymbol
import app.airnox.vault.transport.SapQrCodec
import app.airnox.vault.transport.SapSession
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The device's SESSION responder turn machine. */
class QrSessionResponderControllerTest {

    /** Models the native link's two-stage outbound: a seal writes to the endpoint's queue ([sealed]) and a pump
     * drains it into the carousel ([outbound]), so "sealed while the previous message is still shown" can be
     * expressed. */
    private class FakeLink : QrLink {
        var attached = false
        var deliverNext = false
        /** The endpoint's outbound queue: what a seal writes, drained by the next [pumpQr]. */
        val sealed = mutableListOf<ByteArray>()
        /** The carousel: what the display animates. */
        var outbound: List<ByteArray> = emptyList()
        val ingested = mutableListOf<ByteArray>()
        var cleared = 0
        /** The order of the calls that matter, so an ORDERING claim can actually be asserted. */
        val calls = mutableListOf<String>()
        /** A closed session: every touch then throws, as the native handle does once the manager closed it. */
        var closed = false
        var pumpQrs = 0
        /** Runs at the start of a carousel read: where a case lands a close that overtakes a touch. */
        var onCarouselRead: () -> Unit = {}
        private fun live() = check(!closed) { "session handle is not open" }
        override fun attachQr() { live(); attached = true; calls += "attach" }
        override fun detachQr() { live(); attached = false; calls += "detach" }
        override fun pumpQr(): Boolean {
            live()
            pumpQrs++
            if (sealed.isNotEmpty()) { outbound = outbound + sealed; sealed.clear() }
            val d = deliverNext; deliverNext = false; return d
        }
        override fun ingestQr(frame: ByteArray) { live(); ingested += frame }
        override fun qrCarousel(): List<ByteArray> { onCarouselRead(); live(); return outbound }
        override fun clearQrCarousel() { live(); cleared++; outbound = emptyList() }
        /** The form a message sealed now goes out in, as the session reports it. */
        var frameText = SapQrCodec.FrameText.BASE64URL
        override fun qrFrameText(): SapQrCodec.FrameText { live(); return frameText }
        /** A seal, as the endpoint does it: into the queue, not onto the screen. */
        fun seal(vararg frame: Byte) { sealed += byteArrayOf(*frame) }
    }

    private object StubEncoder : QrFrameEncoder {
        override fun encode(frame: ByteArray, ecc: SapQrCodec.Ecc, form: SapQrCodec.FrameText): QrSymbol =
            QrSymbol(21, ByteArray(21 * 21))
    }

    /** Records the form of every frame it encodes, by the frame's first byte. */
    private class FormEncoder : QrFrameEncoder {
        val forms = mutableListOf<Pair<Int, SapQrCodec.FrameText>>()
        override fun encode(frame: ByteArray, ecc: SapQrCodec.Ecc, form: SapQrCodec.FrameText): QrSymbol =
            QrSymbol(21, ByteArray(21 * 21)).also { forms += frame[0].toInt() to form }
    }

    /** A scripted pump: seals a one-frame outbound response on the tick whose number is in [sealsOn], and returns
     * 1 for that tick — a response is sealed BECAUSE a message was consumed, and the controller now reads that
     * count (it is the only ack an optical link has). */
    private class ScriptedPump(val link: FakeLink, val sealsOn: Set<Int>) {
        var calls = 0
        suspend fun pump(): Int {
            calls++
            if (calls in sealsOn) {
                link.seal(calls.toByte())
                return 1
            }
            return 0
        }
    }

    /** A seam that holds a request from a chosen tick onward, and — like the real one — SEALS a response into the
     * link the moment a decision resolves it. */
    private class ScriptedSeam(val link: FakeLink) : SigningSeam {
        var held: SapSession.PendingSignature? = null
        val approved = mutableListOf<Long>()
        val rejected = mutableListOf<Long>()
        var abandoned = 0
        @Volatile var approvedOn: Thread? = null
        // What an approval comes to: a signature unless a case scripts the key port's failure.
        var outcome = SapSession.ApproveOutcome.SIGNED
        override fun pendingSignature(): SapSession.PendingSignature? = held
        override fun approve(token: Long): SapSession.ApproveOutcome {
            approvedOn = Thread.currentThread()
            approved += token
            held = null
            link.seal(0x11) // TX_SIGN_RESP sealed
            return outcome
        }
        override fun reject(token: Long, reason: SapSession.RejectReason): Boolean {
            rejected += token
            held = null
            link.seal(0x22) // SIGN_REJECT sealed
            return true
        }
        override fun abandonPending(reason: SapSession.FailReason): Boolean {
            val had = held != null
            abandoned++
            link.calls += "abandon"
            held = null
            return had
        }

        /** The desktop's word that what we signed reached the network; null until a case scripts one. */
        var receipt: SapSession.BroadcastReceipt? = null
        override fun broadcastReceipt(): SapSession.BroadcastReceipt? = receipt

        override fun withdrawnToken(): Long = 0L
    }

    private fun pending(
        token: Long = 1L,
        wi: String = "73c5da0a03d2d080",
        chainKey: String = "nt:evm:ci:1",
        digest: Byte = 0,
        kindCode: Int = 1,
    ) = SapSession.PendingSignature(
        token, kindCode, wi,
        arrayOf("urn:mhda:$chainKey:dt:bip44:dp:m/44'/60'/0'/0/0:wi:$wi"),
        arrayOf(chainKey), arrayOf(ByteArray(32) { digest }), arrayOf("evm-keccak256"), "", ByteArray(0),
        arrayOf(notDerived()),
    )

    private val log = RecordingSteps()

    private fun controller(
        link: FakeLink,
        pump: suspend () -> Int,
        phase: () -> SapSession.Phase,
        seam: SigningSeam = ScriptedSeam(link),
        verifySeam: VerifySeam = IdleVerifySeam,
        clock: FakeClock = FakeClock(),
        reshowAfterMs: Long = 12_000L,
        fence: RetiredDriverFence = RetiredDriverFence(),
        signedBefore: Boolean = false,
    ) = QrSessionResponderController(
        link, SapQrCodec.Ecc.M, pump, phase, seam, verifySeam, QrCarousel(StubEncoder), log = log,
        nowMs = clock::now, reshowAfterMs = reshowAfterMs, journal = journal, background = background, fence = fence,
        signedBefore = signedBefore,
    )

    /** Where the decisions are journaled, and the thread an approval runs on (the caller's, unless a case says so). */
    private val sink = RecordingJournalSink()
    private val journal = SessionJournal(null, { sink })
    private var background: java.util.concurrent.Executor = java.util.concurrent.Executor { it.run() }

    /** A clock the test advances by hand — the real one is SystemClock, which throws in a JVM test. */
    private class FakeClock(var t: Long = 1_000L) {
        fun now(): Long = t
        fun advance(ms: Long) { t += ms }
    }

    /** A verify seam that holds an address from a chosen tick onward and — like the real one — SEALS the answer
     * into the link the moment the look is relayed, so the machine flips CONFIRM -> SHOW without a special case. */
    private class ScriptedVerifySeam(val link: FakeLink) : VerifySeam {
        var held: SapSession.PendingVerify? = null
        val acknowledged = mutableListOf<Long>()
        var abandoned = 0
        val reasons = mutableListOf<SapSession.FailReason>()
        override fun pendingVerify(): SapSession.PendingVerify? = held
        override fun acknowledgeVerify(token: Long): Boolean {
            acknowledged += token
            held = null
            link.seal(0x33) // VERIFY_ADDR answer sealed
            return true
        }
        override fun abandonPendingVerify(reason: SapSession.FailReason): Boolean {
            val had = held != null
            abandoned++
            reasons += reason
            link.calls += "abandonVerify"
            held = null
            return had
        }
    }

    private fun pendingVerify(token: Long = 1L) = SapSession.PendingVerify(
        token, 7, "urn:mhda:nt:evm:ci:1:dt:bip44:dp:m/44'/60'/0'/0/0:wi:73c5da0a03d2d080",
        "0x9858EfFD232B4033E47d90003D41EC34EcaEda94", "73c5da0a03d2d080", "nt:evm:ci:1",
    )

    /** A verify seam that never holds anything — these cases are about the frame turns and the sign seam. */
    private object IdleVerifySeam : VerifySeam {
        override fun pendingVerify(): SapSession.PendingVerify? = null
        override fun acknowledgeVerify(token: Long): Boolean = false
        override fun abandonPendingVerify(reason: SapSession.FailReason): Boolean = false
    }

    @Test
    fun aRosterThatCannotBeSealedEndsTheSessionFailedInsteadOfThrowing() = runBlocking {
        val link = FakeLink()
        val c = controller(link, { throw HardwareEnvelopeLockedException("peer-store KEK missing") }, { SapSession.Phase.OPERATIONAL })
        c.start()
        link.deliverNext = true
        assertTrue(c.tick())
        assertEquals(SapSession.Phase.FAILED, c.phase)
        assertTrue(c.done)
        assertEquals(QrSessionResponderController.Turn.SCAN, c.turn)
        assertTrue("a finished session stays finished", c.tick())
        assertEquals(listOf("roster not persisted; the session ends: HardwareEnvelopeLockedException"), log.faults)
    }

    @Test
    fun aSessionThatFailsIsAFaultAndOneThatClosesIsNot() = runBlocking {
        for ((end, faults) in listOf(
            SapSession.Phase.CLOSED to emptyList(),
            SapSession.Phase.FAILED to listOf("phase OPERATIONAL -> FAILED"),
        )) {
            var phase = SapSession.Phase.OPERATIONAL
            val c = controller(FakeLink(), { 0 }, { phase })
            c.start()
            c.tick()
            phase = end
            repeat(2) { assertTrue(c.tick()) }
            assertEquals(end.name, faults, log.faults)
        }
    }

    @Test
    fun scanToShowOnlyWhenAResponseIsSealed() = runBlocking {
        val link = FakeLink()
        val sp = ScriptedPump(link, sealsOn = setOf(3)) // the 3rd pump seals a reply (an accepted step)
        var phase = SapSession.Phase.SETUP
        val c = controller(link, { sp.pump() }, { phase })
        c.start()
        assertTrue(link.attached)
        assertEquals(QrSessionResponderController.Turn.SCAN, c.turn)

        link.deliverNext = true; assertFalse(c.tick()); assertEquals(QrSessionResponderController.Turn.SCAN, c.turn)
        assertFalse(c.tick()); assertEquals(QrSessionResponderController.Turn.SCAN, c.turn)
        phase = SapSession.Phase.OPERATIONAL
        link.deliverNext = true
        assertFalse(c.tick())
        assertEquals(QrSessionResponderController.Turn.SHOW, c.turn)
        assertEquals(1, c.replies)
        assertNotNull(c.symbol)
    }

    @Test
    fun theCapsAnswerGoesOutInBase64UrlAndEveryLaterReplyInBase45OnceCompressionIsNegotiated() = runBlocking {
        val link = FakeLink()
        var phase = SapSession.Phase.SETUP
        var pumps = 0
        val pump: suspend () -> Int = pump@{
            pumps++
            if (pumps == 2) return@pump 0 // a tick with nothing new from the desktop
            link.seal(pumps.toByte())
            // The SESSION_ACK is sealed by the pump that completes the caps exchange: from then on the session
            // reports base45, but that answer was sealed before it.
            if (pumps == 1) {
                phase = SapSession.Phase.OPERATIONAL
                link.frameText = SapQrCodec.FrameText.BASE45
            }
            1
        }
        val encoder = FormEncoder()
        val c = QrSessionResponderController(
            link, SapQrCodec.Ecc.M, pump, { phase }, ScriptedSeam(link), IdleVerifySeam, QrCarousel(encoder),
            log = {}, nowMs = FakeClock()::now, journal = journal,
        )
        c.start()
        link.deliverNext = true
        assertFalse(c.tick())
        assertEquals(QrSessionResponderController.Turn.SHOW, c.turn)
        assertFalse(c.tick()) // the same set animates on: no re-encode in the other form
        assertEquals(listOf(1 to SapQrCodec.FrameText.BASE64URL), encoder.forms)

        c.flipToScan()
        link.deliverNext = true
        assertFalse(c.tick())
        assertEquals(SapQrCodec.FrameText.BASE45, encoder.forms.last().second)
        assertEquals(3, encoder.forms.last().first)
    }

    @Test
    fun showAnimatesAndOnlyTheUserFlipsBack() = runBlocking {
        val link = FakeLink()
        val sp = ScriptedPump(link, sealsOn = setOf(1))
        val phase = SapSession.Phase.OPERATIONAL
        val c = controller(link, { sp.pump() }, { phase })
        c.start()
        link.deliverNext = true
        c.tick() // -> SHOW
        assertEquals(QrSessionResponderController.Turn.SHOW, c.turn)
        c.ingest(byteArrayOf(9)); assertTrue(link.ingested.isEmpty()) // camera off during SHOW
        repeat(4) { c.tick() }
        assertEquals(QrSessionResponderController.Turn.SHOW, c.turn)
        assertNotNull("SHOW keeps a symbol on screen for every tick, not just the first", c.symbol)

        c.flipToScan()
        assertEquals(QrSessionResponderController.Turn.SCAN, c.turn)
        assertNull("the flip stops THIS screen's animation", c.symbol)
        // AND IT KEEPS THE SEALED FRAMES.
        assertEquals("the user's tap must not clear the transport's carousel", 0, link.cleared)
        assertTrue("the frames are still sealed and re-showable", link.qrCarousel().isNotEmpty())
        c.ingest(byteArrayOf(9)); assertEquals(1, link.ingested.size)
    }

    @Test
    fun aReplyTheDesktopNeverReadComesBackOnItsOwn() = runBlocking {
        // The tap says "the desktop has read it" about a screen the user is not looking at. The frames stay and come
        // back.
        val link = FakeLink()
        val sp = ScriptedPump(link, sealsOn = setOf(1))
        val clock = FakeClock()
        val c = controller(link, { sp.pump() }, { SapSession.Phase.OPERATIONAL }, clock = clock)
        c.start()
        link.deliverNext = true
        c.tick()
        assertEquals(QrSessionResponderController.Turn.SHOW, c.turn)
        assertEquals(1, c.replies)

        c.flipToScan()                          // the user's guess, and it is wrong: the desktop never read it
        assertEquals(QrSessionResponderController.Turn.SCAN, c.turn)
        assertFalse("nothing is being re-shown yet", c.reshowing)

        // Nothing comes back. Before the deadline the machine keeps scanning — a desktop taking a second to
        // scan and advance must not be interrupted.
        clock.advance(11_000L)
        assertFalse(c.tick())
        assertEquals(QrSessionResponderController.Turn.SCAN, c.turn)
        assertNull(c.symbol)

        // Past it, the SAME reply is on screen again, and the screen knows to say so.
        clock.advance(1_500L)
        assertFalse(c.tick())
        assertEquals(QrSessionResponderController.Turn.SHOW, c.turn)
        assertTrue(c.reshowing)
        assertNotNull(c.symbol)
        assertEquals("a re-show is not a new reply", 1, c.replies)
        assertEquals("and it never needed a re-seal", 0, link.cleared)

        // One automatic re-show per tap: a desktop that legitimately finished (a skipped broadcast receipt)
        // must not make this flip for ever. Another tap re-arms it.
        c.flipToScan()
        assertFalse(c.reshowing)
        clock.advance(20_000L)
        assertFalse(c.tick())
        assertEquals(QrSessionResponderController.Turn.SHOW, c.turn)
        assertTrue(c.reshowing)
    }

    /** A session that sealed one reply, which the person then flipped away from: back on the camera, the reply kept. */
    private suspend fun flippedAway(link: FakeLink, clock: FakeClock, phase: SapSession.Phase): QrSessionResponderController {
        val sp = ScriptedPump(link, sealsOn = setOf(1))
        val c = controller(link, { sp.pump() }, { phase }, clock = clock)
        c.start()
        c.tick()
        assertEquals(QrSessionResponderController.Turn.SHOW, c.turn)
        c.flipToScan()
        c.cameraBack() // the scan turn composed again
        return c
    }

    @Test
    fun aKeptReplyStaysOffTheScreenWhileTheAnswerToACardIsUp() = runBlocking {
        // The desktop's camera is reading the answer: the last session's reply must not take its place.
        val link = FakeLink()
        val clock = FakeClock()
        val c = flippedAway(link, clock, SapSession.Phase.OPERATIONAL)
        clock.advance(5_000L)
        c.cardAnswered()
        clock.advance(60_000L)
        assertFalse(c.tick())
        assertEquals(QrSessionResponderController.Turn.SCAN, c.turn)
        assertNull(c.symbol)
        assertFalse(c.reshowing)
        assertEquals("the reply is kept, not dropped", 0, link.cleared)
        assertTrue(link.qrCarousel().isNotEmpty())
    }

    @Test
    fun aReplyKeptBehindAnAnswerGetsItsWholeWaitAgainOnceTheCameraIsBack() = runBlocking {
        val link = FakeLink()
        val clock = FakeClock()
        val c = flippedAway(link, clock, SapSession.Phase.OPERATIONAL)
        c.cardAnswered()
        clock.advance(60_000L)
        c.cameraBack()
        clock.advance(11_999L)
        assertFalse(c.tick())
        assertEquals("not at once", QrSessionResponderController.Turn.SCAN, c.turn)
        clock.advance(1L)
        assertFalse(c.tick())
        assertEquals(QrSessionResponderController.Turn.SHOW, c.turn)
        assertTrue(c.reshowing)
    }

    @Test
    fun theCameraComingBackWithNoAnswerUpDoesNotPutOffAKeptReply() = runBlocking {
        val link = FakeLink()
        val clock = FakeClock()
        val c = flippedAway(link, clock, SapSession.Phase.OPERATIONAL)
        clock.advance(11_000L)
        c.cameraBack()
        clock.advance(1_000L)
        assertFalse(c.tick())
        assertEquals(QrSessionResponderController.Turn.SHOW, c.turn)
    }

    @Test
    fun theCameraComingBackWithNothingKeptBringsNothingBack() = runBlocking {
        val link = FakeLink()
        val clock = FakeClock()
        val c = controller(link, { 0 }, { SapSession.Phase.SETUP }, clock = clock)
        c.start()
        c.cardAnswered()
        c.cameraBack()
        clock.advance(60_000L)
        assertFalse(c.tick())
        assertEquals(QrSessionResponderController.Turn.SCAN, c.turn)
        assertFalse(c.reshowing)
    }

    @Test
    fun aFirstCardsAnswerKeepsTheSession() = runBlocking {
        // The desktop asks which phone this is before its first message: that answer belongs to this very session.
        val link = FakeLink()
        val c = controller(link, { 0 }, { SapSession.Phase.SETUP })
        c.start()
        assertFalse(c.tick())
        c.cardAnswered()
        assertFalse(c.tick())
        assertFalse(c.cardAnswerStartsOver)
    }

    @Test
    fun aCardAnsweredAfterTheHandshakesFirstMessageStartsOver() = runBlocking {
        // A desktop that cancelled in mid-handshake: one reply sealed, the session still in its setup.
        val c = flippedAway(FakeLink(), FakeClock(), SapSession.Phase.SETUP)
        c.cardAnswered()
        assertEquals(SapSession.Phase.SETUP, c.phase)
        assertTrue(c.cardAnswerStartsOver)
    }

    @Test
    fun aCardAnsweredInAnOpenSessionStartsOverAndReadingItEndsNothing() = runBlocking {
        val link = FakeLink()
        val c = controller(link, { 0 }, { SapSession.Phase.OPERATIONAL })
        c.start()
        assertFalse(c.tick())
        assertEquals(0, c.replies)
        c.cardAnswered()
        assertTrue(c.cardAnswerStartsOver)
        // The card alone is replayable: until the person's tap the session goes on.
        assertFalse(c.tick())
        assertTrue(link.attached)
        assertFalse(c.done)
        c.ingest(byteArrayOf(9))
        assertEquals(1, link.ingested.size)
    }

    @Test
    fun aReplyOnScreenIsNotACardsAnswer() = runBlocking {
        val link = FakeLink()
        val sp = ScriptedPump(link, sealsOn = setOf(1))
        val c = controller(link, { sp.pump() }, { SapSession.Phase.OPERATIONAL })
        c.start()
        c.tick()
        assertEquals(QrSessionResponderController.Turn.SHOW, c.turn)
        assertFalse(c.cardAnswerStartsOver)
    }

    @Test
    fun aRequestHeldForThePersonOutlivesACard() = runBlocking {
        // The card was read just before the request landed: what the person is looking at stays theirs to answer.
        val link = FakeLink()
        val seam = ScriptedSeam(link)
        val c = controller(link, { 0 }, { SapSession.Phase.OPERATIONAL }, seam)
        c.start()
        c.tick()
        c.cardAnswered()
        seam.held = pending(12)
        c.tick()
        assertEquals(QrSessionResponderController.Turn.CONFIRM, c.turn)
        assertFalse("a tap landing here starts nothing over", c.cardAnswerStartsOver)
        assertEquals(12L, c.confirm.request!!.token)
        assertEquals(0, seam.abandoned)
    }

    @Test
    fun theDesktopsNextMessageIsWhatReleasesAKeptReply() = runBlocking {
        // The only ack an optical link has. A CONSUMED message can only be the desktop's next one, and it
        // sends that only after reading our reply — so the kept frames are released there, not on the tap
        // (a guess) and not on a delivered FRAME (which can be a re-read of the message it is still showing).
        val link = FakeLink()
        val sp = ScriptedPump(link, sealsOn = setOf(1, 3))
        val clock = FakeClock()
        val c = controller(link, { sp.pump() }, { SapSession.Phase.OPERATIONAL }, clock = clock)
        c.start()
        link.deliverNext = true
        c.tick()                                 // reply #1 sealed -> SHOW
        assertEquals(QrSessionResponderController.Turn.SHOW, c.turn)
        c.flipToScan()

        // A frame arrives but no message completes: that is NOT evidence, and the reply stays kept.
        link.deliverNext = true
        assertFalse(c.tick())                    // pump #2 consumes nothing
        assertEquals(0, link.cleared)
        assertEquals(QrSessionResponderController.Turn.SCAN, c.turn)

        // The desktop's next message lands. The stale frames are released BEFORE the new reply drains in, so
        // the carousel that goes on screen is the new one.
        link.deliverNext = true
        assertFalse(c.tick())                    // pump #3 consumes 1 and seals reply #2
        assertEquals("the kept reply was released exactly once", 1, link.cleared)
        assertEquals(QrSessionResponderController.Turn.SHOW, c.turn)
        assertEquals("a new reply counts", 2, c.replies)
        assertFalse("and it is not a re-show", c.reshowing)
        assertNotNull(c.symbol)
    }

    @Test
    fun aTerminalPhaseEndsTheMachine() = runBlocking {
        val link = FakeLink()
        var phase = SapSession.Phase.OPERATIONAL
        val c = controller(link, { 0 }, { phase })
        c.start()
        assertFalse(c.done)
        phase = SapSession.Phase.CLOSED
        assertTrue(c.tick())
        assertTrue(c.done)
        assertTrue(link.cleared >= 1)
    }

    @Test
    fun aHeldSigningRequestParksTheMachineAndTurnsTheCameraOff() = runBlocking {
        // A held request seals NOTHING, so without this turn the machine would sit in SCAN with the camera
        // live while the desktop waits for an answer the user is never asked for.
        val link = FakeLink()
        val seam = ScriptedSeam(link)
        val c = controller(link, { 0 }, { SapSession.Phase.OPERATIONAL }, seam)
        c.start()
        assertFalse(c.tick())
        assertEquals(QrSessionResponderController.Turn.SCAN, c.turn)

        seam.held = pending(5)
        assertFalse(c.tick())
        assertEquals(QrSessionResponderController.Turn.CONFIRM, c.turn)
        assertEquals(5L, c.confirm.request!!.token)

        c.ingest(byteArrayOf(1))
        assertTrue("the camera is inert while a decision is owed", link.ingested.isEmpty())
    }

    @Test
    fun approvingSealsAResponseAndTheNextTickShowsIt() = runBlocking {
        val link = FakeLink()
        val seam = ScriptedSeam(link)
        val c = controller(link, { 0 }, { SapSession.Phase.OPERATIONAL }, seam)
        c.start()
        seam.held = pending(5)
        c.tick()
        assertEquals(QrSessionResponderController.Turn.CONFIRM, c.turn)

        c.confirm.approve(5L)
        assertEquals(listOf(5L), seam.approved)

        assertFalse(c.tick())
        assertEquals("the sealed signature has to be transmitted", QrSessionResponderController.Turn.SHOW, c.turn)
        assertEquals(1, c.replies)
        assertNotNull(c.symbol)
        assertEquals(DeviceConfirmState.Decision.SIGNED, c.confirm.decision)
    }

    @Test
    fun theControllersApprovalRunsOffTheCallingThreadAndIsJournaledBeforeItSigns() = runBlocking {
        val link = FakeLink()
        val seam = ScriptedSeam(link)
        val pool = java.util.concurrent.Executors.newSingleThreadExecutor()
        background = pool
        val c = controller(link, { 0 }, { SapSession.Phase.OPERATIONAL }, seam)
        c.start()
        seam.held = pending(5)
        c.tick()
        var journaledOn: Thread? = null
        sink.beforeDurable = { journaledOn = Thread.currentThread() }

        c.approve(5L)
        pool.shutdown()
        assertTrue(pool.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS))

        val caller = Thread.currentThread()
        assertEquals(listOf(5L), seam.approved)
        assertTrue("the journal write waits off the caller's thread", journaledOn != null && journaledOn !== caller)
        assertTrue("the seam signs off the caller's thread", seam.approvedOn != null && seam.approvedOn !== caller)
        assertEquals(
            listOf(app.airnox.vault.journal.JournalOutcome.APPROVED, app.airnox.vault.journal.JournalOutcome.SIGNED),
            sink.outcomes,
        )
        assertEquals(DeviceConfirmState.Decision.SIGNED, c.confirm.decision)
    }

    @Test
    fun onlyAnApprovalThatSignedCountsAsAReleasedSignature() = runBlocking {
        val link = FakeLink()
        val seam = ScriptedSeam(link)
        val c = controller(link, { 0 }, { SapSession.Phase.OPERATIONAL }, seam)
        c.start()
        seam.held = pending(5)
        c.tick()
        c.confirm.reject(5L)
        c.tick()
        assertFalse("a rejection released nothing", c.releasedSignature)

        seam.outcome = SapSession.ApproveOutcome.SIGN_FAILED
        seam.held = pending(6)
        c.tick()
        c.confirm.approve(6L)
        c.tick()
        assertEquals(DeviceConfirmState.Decision.SIGN_FAILED, c.confirm.decision)
        assertFalse("an approval the key port could not sign released nothing", c.releasedSignature)

        seam.outcome = SapSession.ApproveOutcome.SIGNED
        seam.held = pending(7)
        c.tick()
        c.confirm.approve(7L)
        c.tick()
        assertTrue(c.releasedSignature)

        seam.held = pending(8)
        c.tick()
        c.confirm.reject(8L)
        c.tick()
        assertTrue("a later rejection does not take it back", c.releasedSignature)
    }

    @Test
    fun aSignatureIsUnconfirmedUntilItsOwnReceipt() = runBlocking {
        val link = FakeLink()
        val seam = ScriptedSeam(link)
        val c = controller(link, { 0 }, { SapSession.Phase.OPERATIONAL }, seam)
        c.start()
        seam.held = pending(5)
        c.tick()
        c.confirm.reject(5L)
        c.tick()
        assertFalse("a rejection released nothing", c.signatureUnconfirmed)

        seam.held = pending(6)
        c.tick()
        c.confirm.approve(6L)
        c.tick()
        assertTrue(c.signatureUnconfirmed)
        seam.receipt = SapSession.BroadcastReceipt(6, "nt:evm:ci:1", "0x06")
        c.tick()
        assertFalse("the desktop said it went out", c.signatureUnconfirmed)
        assertTrue("that a signature left is never taken back", c.releasedSignature)

        // Two more: the second one's receipt says nothing of the first.
        seam.receipt = null
        seam.held = pending(7)
        c.tick()
        c.confirm.approve(7L)
        c.tick()
        seam.held = pending(8)
        c.tick()
        c.confirm.approve(8L)
        c.tick()
        seam.receipt = SapSession.BroadcastReceipt(8, "nt:evm:ci:1", "0x08")
        c.tick()
        assertTrue("signature 7 was never heard of again", c.signatureUnconfirmed)
    }

    @Test
    fun aSignedMessageIsNeverUnconfirmed() = runBlocking {
        val link = FakeLink()
        val seam = ScriptedSeam(link)
        val c = controller(link, { 0 }, { SapSession.Phase.OPERATIONAL }, seam)
        c.start()
        seam.held = pending(6)
        c.tick()
        c.confirm.approve(6L)
        c.tick()
        seam.held = pending(7, kindCode = 2)
        c.tick()
        c.confirm.approve(7L)
        seam.receipt = SapSession.BroadcastReceipt(6, "nt:evm:ci:1", "0x06")
        c.tick()
        assertTrue("the message says nothing of the transaction before it", c.signatureUnconfirmed)

        val only = ScriptedSeam(link)
        val m = controller(link, { 0 }, { SapSession.Phase.OPERATIONAL }, only)
        m.start()
        only.held = pending(8, kindCode = 2)
        m.tick()
        m.confirm.approve(8L)
        m.tick()
        assertEquals(DeviceConfirmState.Decision.SIGNED, m.confirm.decision)
        assertFalse("no receipt will come for a message", m.signatureUnconfirmed)
        assertTrue("an unexplained end still says a signature left", m.releasedSignature)
    }

    @Test
    fun aSessionThatReplacesOneWithAnUnconfirmedSignatureKeepsTheWarning() = runBlocking {
        val clock = FakeClock()
        val c = controller(FakeLink(), { 0 }, { SapSession.Phase.SETUP }, clock = clock, signedBefore = true)
        c.start()
        assertFalse(c.tick())
        assertTrue("and hands it on if it is replaced too", c.signatureUnconfirmed)
        assertNull("the old decision itself is not carried", c.confirm.decision)
        assertFalse("nor does it make a fresh session start over", c.cardAnswerStartsOver)
        clock.advance(StallPhase.QR_SESSION.limitMs)
        assertTrue(c.tick())
        assertTrue(c.stalled)
        assertTrue("its silence still sends the person to the desktop", c.releasedSignature)
    }

    @Test
    fun aDesktopSilentAfterASignatureEndsTheSessionKnowingASignatureLeft() = runBlocking {
        val link = FakeLink()
        val seam = ScriptedSeam(link)
        val clock = FakeClock()
        val pool = java.util.concurrent.Executors.newSingleThreadExecutor()
        background = pool
        val c = controller(link, { 0 }, { SapSession.Phase.OPERATIONAL }, seam, clock = clock)
        c.start()
        seam.held = pending(5)
        c.tick()
        c.approve(5L)
        pool.shutdown()
        assertTrue(pool.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS))
        assertFalse(c.tick())
        assertEquals(QrSessionResponderController.Turn.SHOW, c.turn)

        clock.advance(StallPhase.QR_SESSION.limitMs)
        assertTrue(c.tick())
        assertTrue(c.stalled)
        assertTrue("the stall knows a signature left before it", c.releasedSignature)
    }

    @Test
    fun aSessionThatEndsOnTheTickAfterTheApprovalStillKnowsASignatureLeft() = runBlocking {
        val link = FakeLink()
        val seam = ScriptedSeam(link)
        var phase = SapSession.Phase.OPERATIONAL
        val c = controller(link, { 0 }, { phase }, seam)
        c.start()
        seam.held = pending(5)
        c.tick()
        c.confirm.approve(5L)
        phase = SapSession.Phase.FAILED
        assertTrue(c.tick())
        assertTrue(c.releasedSignature)
    }

    @Test
    fun rejectingAlsoSealsAReplyAndReturnsToTheFrameTurns() = runBlocking {
        val link = FakeLink()
        val seam = ScriptedSeam(link)
        val c = controller(link, { 0 }, { SapSession.Phase.OPERATIONAL }, seam)
        c.start()
        seam.held = pending(6)
        c.tick()
        c.confirm.reject(6L)
        assertEquals(listOf(6L), seam.rejected)

        assertFalse(c.tick())
        assertEquals(QrSessionResponderController.Turn.SHOW, c.turn)
        assertEquals(DeviceConfirmState.Decision.REJECTED, c.confirm.decision)
    }

    @Test
    fun aRequestWithdrawnByTheDesktopReleasesTheConfirmTurn() = runBlocking {
        // The seam can be cleared by someone other than this screen (the app-lock sweep, the session ending).
        // The machine must not stay parked on a question nobody can answer any more.
        val link = FakeLink()
        val seam = ScriptedSeam(link)
        val c = controller(link, { 0 }, { SapSession.Phase.OPERATIONAL }, seam)
        c.start()
        seam.held = pending(7)
        c.tick()
        assertEquals(QrSessionResponderController.Turn.CONFIRM, c.turn)

        seam.held = null
        assertFalse(c.tick())
        assertEquals(QrSessionResponderController.Turn.SCAN, c.turn)
        assertNull(c.confirm.request)
    }

    @Test
    fun aDesktopSilentForTheLimitEndsTheSession() = runBlocking {
        val link = FakeLink()
        val clock = FakeClock()
        val c = controller(link, { 0 }, { SapSession.Phase.OPERATIONAL }, clock = clock)
        c.start()
        clock.advance(239_999L)
        assertFalse(c.tick())
        clock.advance(1L)
        assertTrue("the session ends at the limit", c.tick())
        assertFalse("ended by the silence, not by the session", c.done)
        assertTrue(c.stalled)
        assertTrue("and stays ended", c.tick())
        c.close()
        assertFalse(link.attached)
    }

    @Test
    fun aConsumedMessageRestartsTheSilenceWindow() = runBlocking {
        val link = FakeLink()
        val clock = FakeClock()
        var consumed = 0
        val c = controller(link, { consumed }, { SapSession.Phase.OPERATIONAL }, clock = clock)
        c.start()
        clock.advance(239_000L)
        consumed = 1
        assertFalse(c.tick())
        consumed = 0
        clock.advance(239_000L)
        assertFalse("a message at 239 s restarted the window", c.tick())
        clock.advance(1_000L)
        assertTrue(c.tick())
    }

    @Test
    fun anAnsweredCardRestartsTheSilenceWindow() = runBlocking {
        // The desktop's session card asks which phone this is before any message: answering it is the desktop driving.
        val link = FakeLink()
        val clock = FakeClock()
        val c = controller(link, { 0 }, { SapSession.Phase.SETUP }, clock = clock)
        c.start()
        clock.advance(239_000L)
        c.cardAnswered()
        clock.advance(239_000L)
        assertFalse("a card answered at 239 s restarted the window", c.tick())
        clock.advance(1_000L)
        assertTrue(c.tick())
        assertTrue(c.stalled)
    }

    @Test
    fun aHeldRequestPausesTheSilenceWindowAndItsAnswerRestartsIt() = runBlocking {
        val link = FakeLink()
        val seam = ScriptedSeam(link)
        val clock = FakeClock()
        val c = controller(link, { 0 }, { SapSession.Phase.OPERATIONAL }, seam, clock = clock)
        c.start()
        seam.held = pending(7)
        assertFalse(c.tick())
        assertEquals(QrSessionResponderController.Turn.CONFIRM, c.turn)
        clock.advance(10 * 240_000L)
        assertFalse("a person deciding is not a silent desktop", c.tick())
        seam.held = null
        assertFalse(c.tick())
        assertEquals(QrSessionResponderController.Turn.SCAN, c.turn)
        clock.advance(239_999L)
        assertFalse(c.tick())
        clock.advance(1L)
        assertTrue(c.tick())
    }

    @Test
    fun closingAbandonsAHeldRequestBeforeDetaching() = runBlocking {
        // Leaving with a request still held would leave the peer waiting forever AND make its next request
        // answer ERROR(busy), because the seam serves one at a time.
        val link = FakeLink()
        val seam = ScriptedSeam(link)
        val c = controller(link, { 0 }, { SapSession.Phase.OPERATIONAL }, seam)
        c.start()
        seam.held = pending(8)
        c.tick()

        c.close()
        assertEquals(1, seam.abandoned)
        assertNull(seam.held)
        assertFalse(link.attached)
        // THE ordering claim in the name: the abandon must be sealed while the link is still attached.
        // Swapping the two lines in close() leaves both facts above true and only fails here.
        assertEquals(listOf("attach", "abandon", "detach"), link.calls)
    }

    @Test
    fun aSessionEndingUnderTheConfirmScreenTakesItDown() = runBlocking {
        // No decision can reach a spent endpoint. Leaving the screen up would offer an approve that could only
        // ever fail — and would look, to the user, exactly like one that worked.
        val link = FakeLink()
        val seam = ScriptedSeam(link)
        var phase = SapSession.Phase.OPERATIONAL
        val c = controller(link, { 0 }, { phase }, seam)
        c.start()
        seam.held = pending(9)
        c.tick()
        assertEquals(QrSessionResponderController.Turn.CONFIRM, c.turn)

        phase = SapSession.Phase.CLOSED // the desktop closed the session while the user was reading
        assertTrue(c.tick())
        assertNull("the confirm screen comes down with the session", c.confirm.request)
        assertEquals(1, seam.abandoned)
        assertEquals(QrSessionResponderController.Turn.SCAN, c.turn)
        Unit
    }

    @Test
    fun parkingOnAConfirmDoesNotDestroyAnAlreadySealedReply() = runBlocking {
        // A batch can carry a read AND a signature: the read's reply is sealed on the very pump that leaves
        // the signature held. Clearing the carousel to "park" the machine would drop that reply with no
        // re-seal path, and the desktop would wait forever for a response that no longer exists.
        val link = FakeLink()
        val seam = ScriptedSeam(link)
        val c = controller(link, { 0 }, { SapSession.Phase.OPERATIONAL }, seam)
        c.start()

        link.seal(0x77) // a reply the endpoint already sealed and handed over
        seam.held = pending(3)                    // ...on the same pump that left a signature held
        assertFalse(c.tick())

        assertEquals(QrSessionResponderController.Turn.CONFIRM, c.turn)
        assertEquals("the sealed reply is still there to send", 1, link.qrCarousel().size)
        assertEquals("nothing was cleared on the way into CONFIRM", 0, link.cleared)
    }

    @Test
    fun aDecisionForAStaleTokenIsIgnored() = runBlocking {
        // The screen hands back the token it RENDERED. If a swap lands mid-gesture, the release must not
        // approve the request that replaced the one the user read.
        val link = FakeLink()
        val seam = ScriptedSeam(link)
        val c = controller(link, { 0 }, { SapSession.Phase.OPERATIONAL }, seam)
        c.start()
        seam.held = pending(1)
        c.tick()
        seam.held = pending(2, wi = "ffffffffffffffff") // resolved elsewhere, replaced within one tick
        c.tick()

        c.confirm.approve(1L) // the token the user actually read
        assertTrue("the superseded request must not be approved", seam.approved.isEmpty())
        assertNull(c.confirm.decision)

        c.confirm.approve(2L) // the one now on screen
        assertEquals(listOf(2L), seam.approved)
    }

    // ── the VERIFY_ADDR seam rides the same machine ─────────────────────────────────────────────────────

    @Test
    fun aHeldAddressParksTheMachineAndTheLookSealsAnAnswerTheNextTickShows() = runBlocking {
        val link = FakeLink()
        val verify = ScriptedVerifySeam(link)
        val c = controller(link, { 0 }, { SapSession.Phase.OPERATIONAL }, verifySeam = verify)
        c.start()
        assertFalse(c.tick())
        assertEquals(QrSessionResponderController.Turn.SCAN, c.turn)

        verify.held = pendingVerify(9)
        assertFalse(c.tick())
        assertEquals("a held address parks the machine like a held signature", QrSessionResponderController.Turn.CONFIRM, c.turn)
        assertEquals(9L, c.verify.request!!.token)
        assertNull("the sign seam holds nothing", c.confirm.request)
        c.ingest(byteArrayOf(1))
        assertTrue("the camera is inert while a look is owed", link.ingested.isEmpty())

        c.verify.acknowledge(9L)
        assertEquals(listOf(9L), verify.acknowledged)
        assertEquals(DeviceVerifyState.Outcome.ACKNOWLEDGED, c.verify.outcome)
        assertFalse(c.tick())
        assertEquals("the sealed answer has to be transmitted", QrSessionResponderController.Turn.SHOW, c.turn)
        assertEquals(1, c.replies)
    }

    @Test
    fun leavingOrATerminalPhaseAbandonsAHeldAddress() = runBlocking {
        val link = FakeLink()
        val verify = ScriptedVerifySeam(link)
        val c = controller(link, { 0 }, { SapSession.Phase.OPERATIONAL }, verifySeam = verify)
        c.start()
        verify.held = pendingVerify(2)
        c.tick()
        assertEquals(QrSessionResponderController.Turn.CONFIRM, c.turn)
        c.close()
        assertEquals("close() tells the desktop (busy) rather than dropping the address", 1, verify.abandoned)
        // Nobody declined anything and no window ran out, so leaving answers busy.
        assertEquals(listOf(SapSession.FailReason.BUSY), verify.reasons)
        assertTrue("…before the link is detached", link.calls.indexOf("abandonVerify") < link.calls.indexOf("detach"))

        val link2 = FakeLink()
        val verify2 = ScriptedVerifySeam(link2)
        var phase = SapSession.Phase.OPERATIONAL
        val c2 = controller(link2, { 0 }, { phase }, verifySeam = verify2)
        c2.start()
        verify2.held = pendingVerify(3)
        c2.tick()
        phase = SapSession.Phase.CLOSED
        assertTrue("a terminal phase ends the machine", c2.tick())
        assertEquals("…and abandons the held address so a reused seam carries nothing", 1, verify2.abandoned)
        assertEquals("a spent endpoint's sweep is busy too", listOf(SapSession.FailReason.BUSY), verify2.reasons)
        assertEquals(QrSessionResponderController.Turn.SCAN, c2.turn)
    }

    @Test
    fun bothSeamsHeldParkOnceAndTheAddressStaysCurrentBehindTheSignature() = runBlocking {
        // The desktop can hold a signature AND an address at once (independent seams). The sign screen wins,
        // but the address projection must not go stale behind it: a withdrawn verification disappears while
        // the signature is still being decided.
        val link = FakeLink()
        val seam = ScriptedSeam(link)
        val verify = ScriptedVerifySeam(link)
        val c = controller(link, { 0 }, { SapSession.Phase.OPERATIONAL }, seam, verify)
        c.start()
        seam.held = pending(5)
        verify.held = pendingVerify(6)
        assertFalse(c.tick())
        assertEquals(QrSessionResponderController.Turn.CONFIRM, c.turn)
        assertEquals(5L, c.confirm.request!!.token)
        assertEquals(6L, c.verify.request!!.token)

        verify.held = null // the desktop withdrew it (or the app-lock sweep took it)
        assertFalse(c.tick())
        assertNull("the address projection followed the seam while the signature is still held", c.verify.request)
        assertEquals(QrSessionResponderController.Turn.CONFIRM, c.turn)
        assertEquals(5L, c.confirm.request!!.token)
    }

    @Test
    fun signAnotherStartsOnTheCameraTurnCarryingNothingFromTheLastSession() = runBlocking {
        // "Sign another" re-opens a session rather than reviving the finished one. What must be true is that the next
        // signature cannot inherit the last one's request, decision or receipt — so the flow builds a NEW controller
        // and drops the old one.
        val firstLink = FakeLink()
        val firstSeam = ScriptedSeam(firstLink)
        val first = controller(firstLink, { 0 }, { SapSession.Phase.OPERATIONAL }, firstSeam)
        first.start()
        firstSeam.held = pending(41)
        first.tick()
        first.confirm.approve(41)
        firstSeam.receipt = SapSession.BroadcastReceipt(41, "nt:evm:ci:11155111", "0xf9347e75a558e")
        first.tick()
        assertEquals(DeviceConfirmState.Decision.SIGNED, first.confirm.decision)
        assertNotNull("the first session ends holding a receipt worth losing", first.confirm.sent)

        // What the flow does when the user taps Sign another.
        first.close()
        assertNull("the finished session keeps nothing held", firstSeam.held)

        val nextLink = FakeLink()
        val nextSeam = ScriptedSeam(nextLink)
        val next = controller(nextLink, { 0 }, { SapSession.Phase.OPERATIONAL }, nextSeam)
        next.start()

        assertEquals("lands on the camera turn, not on the last outcome",
            QrSessionResponderController.Turn.SCAN, next.turn)
        assertNull("no request carried over", next.confirm.request)
        assertNull("no decision carried over", next.confirm.decision)
        assertNull("no broadcast receipt carried over", next.confirm.sent)
        // And the OLD one still remembers its own outcome — the flow drops it, nothing mutates it. A shared
        // confirm state between the two would show the previous transaction's hash under the next signature.
        assertEquals(DeviceConfirmState.Decision.SIGNED, first.confirm.decision)
    }

    @Test
    fun aLockThatClosesTheSessionInsideThePumpEndsTheScreenAndLeavesTheLocksAnswerAlone() = runBlocking {
        val link = FakeLink()
        val seam = ScriptedSeam(link).apply { held = pending() }
        val fence = RetiredDriverFence()
        val lock = QrSessionResponderController.lockFlush(fence)
        var pumps = 0
        val c = controller(link, {
            // The second tick's pump waits on the manager while the lock journals and answers what is held, retires
            // this session's fence and closes the driver.
            if (++pumps == 2) {
                journal.heldEnded(seam, IdleVerifySeam, JournalOutcome.APP_LOCKED)
                seam.held = null
                lock.retire(OutboundFlush.Cause.LOCK)
                link.closed = true
            }
            0
        }, { SapSession.Phase.OPERATIONAL }, seam = seam, fence = fence)
        c.start()
        assertFalse(c.tick())
        assertEquals(QrSessionResponderController.Turn.CONFIRM, c.turn)

        assertTrue("a close under the tick ends the screen instead of crashing it", c.tick())
        assertEquals(SapSession.Phase.FAILED, c.phase)
        assertEquals(QrSessionResponderController.Turn.SCAN, c.turn)
        assertNull("the held request leaves the screen", c.confirm.request)
        assertEquals("and the screen says the link went", DeviceConfirmState.Decision.SESSION_GONE, c.confirm.decision)
        assertEquals("the stand-down never touches the seam", 0, seam.abandoned)
        assertEquals("nothing journalled past the lock's own entry", listOf(JournalOutcome.APP_LOCKED), sink.outcomes)
        assertTrue("every later tick is a no-op", c.tick())
    }

    @Test
    fun aRetirementInsideThePumpEndsTheTickBeforeTheDrainTouchesTheLink() = runBlocking {
        val link = FakeLink()
        val fence = RetiredDriverFence()
        // The lock retires BEFORE it closes, so the link still answers here: only the fence says it is going.
        val c = controller(link, { fence.retire(); 0 }, { SapSession.Phase.OPERATIONAL }, fence = fence)
        c.start()
        assertTrue(c.tick())
        assertEquals("only the inbound pump ran, not the drain after it", 1, link.pumpQrs)
        assertEquals(SapSession.Phase.FAILED, c.phase)
    }

    @Test
    fun aCloseThatOvertakesATouchPastTheCheckStandsTheScreenDownInsteadOfThrowing() = runBlocking {
        val link = FakeLink()
        val fence = RetiredDriverFence()
        val c = controller(link, { 0 }, { SapSession.Phase.OPERATIONAL }, fence = fence)
        c.start()
        link.onCarouselRead = { fence.retire(); link.closed = true }
        assertTrue(c.tick())
        assertEquals(SapSession.Phase.FAILED, c.phase)
    }

    @Test
    fun aTickAfterTheRetirementTouchesNothingAndAFrameIsDropped() = runBlocking {
        val link = FakeLink()
        val fence = RetiredDriverFence()
        var pumps = 0
        val c = controller(link, { pumps++; 0 }, { SapSession.Phase.OPERATIONAL }, fence = fence)
        c.start()
        QrSessionResponderController.lockFlush(fence).retire(OutboundFlush.Cause.UNPAIR)
        link.closed = true
        c.ingest(byteArrayOf(9))
        assertTrue("a frame for a retired session is dropped", link.ingested.isEmpty())
        assertTrue(c.tick())
        assertEquals("the retired session is not pumped", 0, pumps)
        assertEquals(0, link.pumpQrs)
    }

    @Test
    fun leavingTheScreenWhileTheTickWaitsInThePumpEndsTheTickThere() = runBlocking {
        val link = FakeLink()
        lateinit var c: QrSessionResponderController
        var pumps = 0
        // The screen's dispose runs close() while the tick is suspended in the second pump.
        c = controller(link, { if (++pumps == 2) c.close(); 0 }, { SapSession.Phase.OPERATIONAL })
        c.start()
        assertFalse(c.tick())
        val before = link.pumpQrs
        assertTrue("the tick ends on a link the screen let go", c.tick())
        assertEquals("no drain on the detached link", before + 1, link.pumpQrs)
        assertFalse(link.attached)
    }

    @Test
    fun theQrLockFlushCarriesNothingAndRetiresTheFence() = runBlocking {
        val fence = RetiredDriverFence()
        val flush = QrSessionResponderController.lockFlush(fence)
        assertFalse("an optical link has nothing to push on the way down", flush.flush())
        assertFalse(fence.isRetired)
        flush.retire(OutboundFlush.Cause.LOCK)
        assertTrue(fence.isRetired)
    }

    /** A screening entry for a family this build cannot decode — the honest default for a fixture that is not
     * about the screening. */
    private fun notDerived() = SapSession.ScreenedOperation(
        derivationCode = 0, kindCode = 0, counterparty = "", recipient = "", spender = "", amount = "",
        amountUnitCode = 0, nativeValue = "", gasLimit = 0L,
        findingCodes = IntArray(0), findingSeverities = IntArray(0), findingSubjects = emptyArray(),
    )

    // ---- the hint toward the desktop's way back to its code ---------------------------------------------------

    @Test
    fun aScanTurnThatDecodesNothingForTheHintTimeSaysSo() = runBlocking {
        val link = FakeLink()
        val clock = FakeClock()
        val c = controller(link, { 0 }, { SapSession.Phase.SETUP }, clock = clock)
        c.start()
        assertFalse(c.tick())
        assertFalse(c.scanQuiet)
        clock.advance(QrSessionResponderController.SCAN_HINT_AFTER_MS - 1)
        c.tick()
        assertFalse("not before the time", c.scanQuiet)
        clock.advance(1)
        c.tick()
        assertTrue(c.scanQuiet)
    }

    @Test
    fun aDecodedCodeTakesTheHintAwayAndStartsTheCountAgain() = runBlocking {
        val link = FakeLink()
        val clock = FakeClock()
        val c = controller(link, { 0 }, { SapSession.Phase.SETUP }, clock = clock)
        c.start()
        clock.advance(QrSessionResponderController.SCAN_HINT_AFTER_MS)
        c.tick()
        assertTrue(c.scanQuiet)
        c.ingest(byteArrayOf(1))
        c.tick()
        assertFalse("a code decoded", c.scanQuiet)
        clock.advance(QrSessionResponderController.SCAN_HINT_AFTER_MS - 1)
        c.tick()
        assertFalse(c.scanQuiet)
        clock.advance(1)
        c.tick()
        assertTrue("quiet again for the whole time since the code", c.scanQuiet)
    }

    @Test
    fun theHintGoesWithTheTurnAndAFlipBackStartsTheCountAgain() = runBlocking {
        val link = FakeLink()
        val clock = FakeClock()
        val sp = ScriptedPump(link, sealsOn = setOf(3))
        val c = controller(link, { sp.pump() }, { SapSession.Phase.OPERATIONAL }, clock = clock)
        c.start()
        c.tick()
        clock.advance(QrSessionResponderController.SCAN_HINT_AFTER_MS)
        c.tick()
        assertTrue(c.scanQuiet)
        c.tick() // the third pump seals a reply: the turn is SHOW
        assertEquals(QrSessionResponderController.Turn.SHOW, c.turn)
        assertFalse("a new turn", c.scanQuiet)
        clock.advance(QrSessionResponderController.SCAN_HINT_AFTER_MS)
        c.flipToScan()
        c.tick()
        assertEquals(QrSessionResponderController.Turn.SCAN, c.turn)
        assertFalse("the count starts with the turn", c.scanQuiet)
    }

    @Test
    fun theCameraComingBackStartsTheCountAgain() = runBlocking {
        val link = FakeLink()
        val clock = FakeClock()
        val c = controller(link, { 0 }, { SapSession.Phase.SETUP }, clock = clock)
        c.start()
        clock.advance(QrSessionResponderController.SCAN_HINT_AFTER_MS)
        c.tick()
        assertTrue(c.scanQuiet)
        c.cameraBack()
        assertFalse(c.scanQuiet)
        clock.advance(QrSessionResponderController.SCAN_HINT_AFTER_MS - 1)
        c.tick()
        assertFalse(c.scanQuiet)
    }

    @Test
    fun anEndedSessionDropsTheHint() = runBlocking {
        val link = FakeLink()
        val clock = FakeClock()
        var phase = SapSession.Phase.OPERATIONAL
        val c = controller(link, { 0 }, { phase }, clock = clock)
        c.start()
        clock.advance(QrSessionResponderController.SCAN_HINT_AFTER_MS)
        c.tick()
        assertTrue(c.scanQuiet)
        phase = SapSession.Phase.CLOSED
        assertTrue(c.tick())
        assertFalse(c.scanQuiet)
    }
}
