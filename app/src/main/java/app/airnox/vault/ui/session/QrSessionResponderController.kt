package app.airnox.vault.ui.session

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.airnox.vault.crypto.HardwareEnvelopeLockedException
import app.airnox.vault.device.OutboundFlush
import app.airnox.vault.device.PeerStallWatch
import app.airnox.vault.device.RetiredDriverFence
import app.airnox.vault.device.SigningSeam
import app.airnox.vault.device.StallPhase
import app.airnox.vault.device.VerifySeam
import app.airnox.vault.diag.LogcatSteps
import app.airnox.vault.diag.StepLog
import app.airnox.vault.transport.QrCarousel
import app.airnox.vault.transport.QrLink
import app.airnox.vault.transport.QrSymbol
import app.airnox.vault.transport.SapQrCodec
import app.airnox.vault.transport.SapSession
import java.util.concurrent.Executor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor

/** The device's RESPONDER turn machine for an operational SAP session over the animated-QR link: the phone half of
 * the bootstrap sync (reads the native dispatcher auto-serves) and of an interactive signature (never
 * auto-served). */
class QrSessionResponderController(
    private val link: QrLink,
    private val ecc: SapQrCodec.Ecc,
    private val pump: suspend () -> Int,          // SapSessionManager.pump (serialized) — processes + persists
    private val currentPhase: () -> SapSession.Phase, // driver::phase — the session phase source
    seam: SigningSeam,                            // driver — what is held, and how a human decision reaches it
    verifySeam: VerifySeam,                       // driver — the address held for this screen, and the look
    private val carousel: QrCarousel = QrCarousel(),
    private val log: StepLog = LogcatSteps(TAG), // injected so the JVM unit test passes a no-op
    private val nowMs: () -> Long = { SystemClock.elapsedRealtime() }, // injected: the JVM test drives it
    /** How long a reply the user has flipped away from waits for the desktop's next message before this side shows
     * it again. Long enough that the desktop's own scan-and-advance (about a second) is never interrupted, short
     * enough that a mistaken tap costs a pause rather than the run. */
    private val reshowAfterMs: Long = RESHOW_AFTER_MS,
    journal: SessionJournal,                      // driver.journal — where every decision is recorded
    // Where an approval runs: it waits for its journal entry to reach the disk, never on the main thread.
    private val background: Executor = Dispatchers.IO.asExecutor(),
    // How long the desktop may stay silent before the phone ends the session: the phase's value, a test's own.
    private val stallLimitMs: Long = StallPhase.QR_SESSION.limitMs,
    // Shared with this session's [lockFlush], so the manager's close of the driver stands this controller down.
    private val fence: RetiredDriverFence = RetiredDriverFence(),
    // Whether a session this one replaces left a signature unconfirmed ([signatureUnconfirmed]): the doubt outlives it.
    private val signedBefore: Boolean = false,
) {
    enum class Turn { SCAN, SHOW, CONFIRM }

    /** The held request and the human decision over it. The screen renders this during [Turn.CONFIRM]. */
    val confirm = DeviceConfirmState(seam, journal, log)

    /** The held address verification and the human look over it. Also rendered during [Turn.CONFIRM]. */
    val verify = DeviceVerifyState(verifySeam, journal, log, nowMs)

    /** Relay the person's APPROVAL of [token] off the calling thread: [DeviceConfirmState.approve] writes the
     * journal entry and waits for the disk before the seam signs. */
    fun approve(token: Long) {
        background.execute { confirm.approve(token) }
    }

    var turn by mutableStateOf(Turn.SCAN)
        private set
    var symbol by mutableStateOf<QrSymbol?>(null)
        private set
    var phase by mutableStateOf(SapSession.Phase.SETUP)
        private set
    var replies by mutableIntStateOf(0)
        private set

    /** True while the screen is showing a reply for the SECOND time because nothing came back from the desktop. */
    var reshowing by mutableStateOf(false)
        private set

    /** When the user last tapped "the desktop has read it" over a reply that is still sealed in the transport, or
     * null when there is nothing kept. Set by [flipToScan], cleared either by the desktop's next message arriving
     * (the only evidence this side can have that the reply WAS read) or by the re-show. */
    private var flippedAwayAtMs: Long? = null

    // The answer to the desktop's session card is on screen: a kept reply waits, or it would take the answer's place.
    private var cardAnswerUp = false

    /** Whether the tap that says the desktop has read this phone's answer starts the screen over: the desktop
     * shows its card only before a session, so one that has taken a message was left. */
    val cardAnswerStartsOver: Boolean
        get() = turn == Turn.SCAN && (replies > 0 || phase != SapSession.Phase.SETUP)

    /** The sealed set last drained, and the text form it was sealed under: a set keeps the form of the tick that
     * sealed it, so the SESSION_ACK (sealed as the caps exchange completes) goes out in base64url and every later
     * reply in base45 once compression was negotiated ([QrLink.qrFrameText]). */
    private var sealedSet: List<ByteArray> = emptyList()
    private var sealedForm = SapQrCodec.FrameText.BASE64URL

    /** Set once the desktop stayed silent past [stallLimitMs] (no message consumed, no reply sealed; a held
     * request pauses the count): the session is over here, and [tick] says so. */
    var stalled by mutableStateOf(false)
        private set

    /** Whether this session released a signature, or replaced one that did. Never cleared: "Sign another" builds a
     * new controller. */
    var releasedSignature by mutableStateOf(signedBefore)
        private set

    // The tokens of the transactions signed here whose broadcast receipt has not come; the screen reports them.
    private var unconfirmed by mutableStateOf(emptySet<Long>())

    /** Whether a transaction was signed, here or in the session this one replaced, and no receipt for it ever
     * came. A receipt names one signature, so one heard here settles nothing of the session before. A signed
     * message never counts: the desktop sends no receipt for one. */
    val signatureUnconfirmed: Boolean get() = signedBefore || unconfirmed.isNotEmpty()

    /** True once the SCAN turn has decoded no code for [SCAN_HINT_AFTER_MS]: the desktop may have turned its
     * camera on and stopped showing anything, and the screen points at its way back. */
    var scanQuiet by mutableStateOf(false)
        private set

    // When this SCAN turn (or its camera) began, and when the camera last decoded a code; the later one starts the
    // quiet count. The decode is written on the analyzer's thread.
    private var scanSinceMs = 0L
    @Volatile private var lastCodeAtMs = 0L

    // Ticked, never scheduled: [tick] decides it on the display cadence; the window lives as long as this controller.
    private val stall = PeerStallWatch(nowMs, { _, _ -> {} }, { stalled = true }, { stallLimitMs })

    val done: Boolean get() = phase == SapSession.Phase.CLOSED || phase == SapSession.Phase.UNPAIRED ||
        phase == SapSession.Phase.FAILED

    fun start() {
        link.attachQr()
        phase = currentPhase()
        stall.arm(StallPhase.QR_SESSION)
        scanSinceMs = nowMs()
    }

    /** A frame the camera decoded, on the analyzer thread. Only one request is held at a time; a second one is
     * refused as busy. */
    fun ingest(frame: ByteArray) {
        if (turn != Turn.SCAN) return
        lastCodeAtMs = nowMs()
        fence.call(Unit) { link.ingestQr(frame) }
    }

    /** The scan turn's camera is up again (after the hello that answered a card): the quiet count starts over, as
     * the camera was down meanwhile. */
    fun cameraBack() {
        scanSinceMs = nowMs()
        scanQuiet = false
        if (!cardAnswerUp) return
        cardAnswerUp = false
        // A reply kept behind the answer gets its whole wait again, or it would come back on this very tick.
        if (flippedAwayAtMs != null) flippedAwayAtMs = nowMs()
    }

    /** One tick on the display cadence. Returns true once the session is done, [stalled], or its driver retired. */
    suspend fun tick(): Boolean {
        // Read before anything below can end the session: the decision lands off this thread, between two ticks.
        noteSignature()
        if (done || stalled) return true
        return fence.call(null) { tickLive() } ?: standDown()
    }

    // The tick over a live driver: null when the driver was retired while the pump was suspended.
    private suspend fun tickLive(): Boolean? {
        val formBefore = link.qrFrameText() // the form of whatever this tick's pump seals
        link.pumpQr()   // deliver scanned inbound frames to the session transport
        val consumed = try {
            pump()                   // process complete messages: accept, seal any owed response, persist
        } catch (e: HardwareEnvelopeLockedException) {
            // The roster could not be sealed: the session ends failed, as a BLE or NFC link ends on the same fault.
            log.fault("roster not persisted; the session ends", e)
            phase = SapSession.Phase.FAILED
            ended()
            return true
        }
        // The pump is the tick's one suspension, so a lock's close lands there: past it, the reads below would fault
        // the closed seam onto the confirm screen instead of throwing.
        if (fence.isRetired) return null
        // THE ACK AN OPTICAL LINK DOES NOT HAVE.
        if (consumed > 0) {
            stall.progress()
            releaseKeptReply_()
        }
        link.pumpQr()                // drain the newly-sealed response into the carousel
        latchSealedForm(formBefore)
        val before = phase
        phase = currentPhase()
        if (done) {
            if (phase == SapSession.Phase.FAILED) log.fault("phase $before -> $phase")
            ended()
            return true
        }

        // The held request is decided before the seal check, because it seals nothing. Both requests are read on
        // every tick, so a withdrawn one never lingers behind the other.
        val signHeld = confirm.refresh()
        noteSignature() // the refresh reads the receipt
        val verifyHeld = verify.refresh()
        if (signHeld || verifyHeld) {
            scanQuiet = false
            if (turn != Turn.CONFIRM) {
                // DO NOT clear the display here. clearQrCarousel() drops frames the endpoint has ALREADY sealed and
                // handed over — and a batch that carries a read and a signature together seals the read's reply on
                // the very pump that leaves the signature held.
                turn = Turn.CONFIRM
                stall.pause() // the person's decision owns the clock
                log(if (signHeld) "turn -> CONFIRM (a signing request is held for a human decision)"
                    else "turn -> CONFIRM (an address is held for the user to compare)")
            }
            return false
        }
        if (turn == Turn.CONFIRM) {
            // Resolved (by us, by the app-lock sweep, or by the desktop giving up) — back to the frame turns.
            turn = Turn.SCAN
            scanSinceMs = nowMs()
            stall.arm(StallPhase.QR_SESSION)
            log("turn CONFIRM -> SCAN (the request is resolved)")
        }

        // A kept reply keeps the carousel non-empty, so the seal check below cannot tell a NEW response from
        // the one the user flipped away from — this branch owns that case, and it is the re-show.
        val awayAt = flippedAwayAtMs
        if (turn == Turn.SCAN && awayAt != null && !cardAnswerUp && nowMs() - awayAt >= reshowAfterMs) {
            turn = Turn.SHOW
            // One automatic re-show per tap: only another tap re-arms it, so a desktop that has legitimately
            // finished (a skipped broadcast receipt) does not make this flip forever.
            flippedAwayAtMs = null
            reshowing = true
            log("turn SCAN -> SHOW (nothing came back in ${reshowAfterMs} ms; the same reply, shown again)")
        }
        if (turn == Turn.SCAN && link.qrCarousel().isNotEmpty() && flippedAwayAtMs == null && !reshowing) {
            turn = Turn.SHOW
            replies++
            stall.progress()
            log("turn SCAN -> SHOW (response #$replies sealed)")
        }
        if (turn == Turn.SHOW) {
            carousel.displayFrames(link.qrCarousel(), ecc, sealedForm)
            symbol = carousel.current()
        }
        scanQuiet = turn == Turn.SCAN && nowMs() - maxOf(scanSinceMs, lastCodeAtMs) >= SCAN_HINT_AFTER_MS
        if (stall.check()) log("the desktop stayed silent for ${stallLimitMs} ms; the session ends")
        return stalled
    }

    /** The scan turn answered the desktop's session card: the desktop is driving this sync, so its silence window
     * starts again, as it does for a consumed message, and a kept reply stays off the screen until [cameraBack]. */
    fun cardAnswered() {
        stall.progress()
        cardAnswerUp = true
    }

    /** The user's explicit flip back to scanning: the desktop has read the reply and shows its next message. Now
     * only this screen's animation stops: [tick] brings the same frames back if the desktop's next message does
     * not arrive within [reshowAfterMs], and releases them for real when it does. */
    fun flipToScan() {
        if (turn != Turn.SHOW) return
        turn = Turn.SCAN
        flippedAwayAtMs = nowMs()
        scanSinceMs = nowMs()
        reshowing = false
        // Not clearDisplay(): the frames stay sealed in the transport.
        carousel.clear()
        symbol = null
        log("turn SHOW -> SCAN (user tap; the reply stays sealed for ${reshowAfterMs} ms)")
    }

    /** Leaving the screen. Abandons a held request FIRST — with the session still alive, so the ERROR can be
     * sealed — and only then detaches the link. Sealing still matters — the seam is cleared, so the peer's next
     * request is not refused ERROR(busy) — and it costs nothing. */
    fun close() {
        // FIRST: a tick suspended in the pump resumes onto the link this detaches, and must stand down there.
        fence.retire()
        stall.end()
        flippedAwayAtMs = null
        reshowing = false
        scanQuiet = false
        runCatching { confirm.abandon() }
        runCatching { verify.abandon(SapSession.FailReason.BUSY) }
        runCatching { link.detachQr() }
    }

    // Reads what the confirm state knows of a released signature. A token leaves only by its own receipt, so one whose
    // receipt came together with the next request stays: the warning it keeps is the safe side.
    private fun noteSignature() {
        if (confirm.decision != DeviceConfirmState.Decision.SIGNED) return
        releasedSignature = true
        val signed = confirm.decided ?: return
        if (signed.kind == SapSession.PendingSignature.Kind.MESSAGE) return // no receipt will come
        if (confirm.sent == null) unconfirmed += signed.token else unconfirmed -= signed.token
    }

    // No decision can reach a spent endpoint, so the confirm screen must not stay up over one — and refresh() alone
    // would keep it there while the phase is CLOSED but the seam still reports what it holds.
    private fun ended() {
        clearDisplay()
        flippedAwayAtMs = null
        reshowing = false
        scanQuiet = false
        confirm.abandon()
        verify.abandon(SapSession.FailReason.BUSY)
        turn = Turn.SCAN
        stall.end()
    }

    /** The driver was retired under this screen: a lock or an unpair closed it ([lockFlush]), having already
     * answered and journalled what was held, or [close] let it go. */
    private fun standDown(): Boolean {
        phase = SapSession.Phase.FAILED
        carousel.clear()
        symbol = null
        flippedAwayAtMs = null
        reshowing = false
        scanQuiet = false
        confirm.linkLost()
        verify.linkLost()
        turn = Turn.SCAN
        log("the session was closed under this screen; the screen stands down")
        return true
    }

    /** The kept reply's frames have done their job — the desktop moved on — so stop re-showing them. */
    private fun releaseKeptReply_() {
        if (flippedAwayAtMs == null && !reshowing) return
        flippedAwayAtMs = null
        reshowing = false
        runCatching { link.clearQrCarousel() }
        log("the desktop's next message arrived; the sealed reply is released")
    }

    private fun latchSealedForm(form: SapQrCodec.FrameText) {
        val now = link.qrCarousel()
        if (now.size == sealedSet.size && now.indices.all { now[it].contentEquals(sealedSet[it]) }) return
        sealedSet = now
        sealedForm = form
    }

    private fun clearDisplay() {
        runCatching { link.clearQrCarousel() }
        carousel.clear()
        symbol = null
    }

    companion object {
        private const val TAG = "QrSession"

        /** See [reshowAfterMs]. */
        private const val RESHOW_AFTER_MS = 12_000L

        /** How long a SCAN turn decodes nothing before [scanQuiet] points at the desktop's way back to its code. */
        const val SCAN_HINT_AFTER_MS = 15_000L

        /** A QR session's half of a lock or an unpair: there is nothing to flush, because an optical link sends
         * only what a screen shows, so it only retires [fence]. */
        fun lockFlush(fence: RetiredDriverFence): OutboundFlush = object : OutboundFlush {
            override suspend fun flush(): Boolean = false
            override fun retire(cause: OutboundFlush.Cause) = fence.retire()
        }
    }
}
