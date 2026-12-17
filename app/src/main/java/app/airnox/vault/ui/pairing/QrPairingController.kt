package app.airnox.vault.ui.pairing

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.airnox.vault.device.PairingHandshake
import app.airnox.vault.device.PeerStallWatch
import app.airnox.vault.device.RetiredDriverFence
import app.airnox.vault.device.SapPairingDriver
import app.airnox.vault.device.StallPhase
import app.airnox.vault.diag.LogcatSteps
import app.airnox.vault.diag.StepLog
import app.airnox.vault.transport.QrCarousel
import app.airnox.vault.transport.QrLink
import app.airnox.vault.transport.QrSymbol
import app.airnox.vault.transport.SapPairingSession
import app.airnox.vault.transport.SapQrCodec

/** Drives a pairing over animated QR as the responder. One screen and one camera, so the phone either scans or
 * shows; it moves on only when a handshake step was accepted, never on a count or a timer. */
class QrPairingController(
    private val handshake: PairingHandshake,
    private val link: QrLink,
    private val ecc: SapQrCodec.Ecc,
    private val carousel: QrCarousel = QrCarousel(),
    // The transition log (no secrets: phases, turns, counts). Injected so the JVM unit test, where
    // android.util.Log is a stub that throws, can pass a no-op; the app keeps logcat.
    private val log: StepLog = LogcatSteps(TAG),
    private val nowMs: () -> Long = { SystemClock.elapsedRealtime() }, // injected: the JVM test drives it
    // How long the desktop may consume nothing before the pairing stops: the phase's value, a test's own.
    private val stallLimitMs: Long = StallPhase.QR_PAIRING.limitMs,
    private val onStalled: () -> Unit = {},
    // The driver's own ([SapPairingDriver.fence]): retired before the endpoint closes, by a lock or by [close].
    private val fence: RetiredDriverFence = RetiredDriverFence(),
) {
    enum class Turn { SCAN, SHOW }

    /** Set once the desktop consumed no message for [stallLimitMs] ([onStalled] hears it once); [tick] then idles. */
    var stalled by mutableStateOf(false)
        private set

    // Ticked, never scheduled: [tick] decides it on the display cadence.
    private val stall = PeerStallWatch(nowMs, { _, _ -> {} }, { stalled = true; onStalled() }, { stallLimitMs })

    var turn by mutableStateOf(Turn.SCAN)
        private set

    /** The symbol to show in the SHOW turn (the carousel's current frame), null otherwise. */
    var symbol by mutableStateOf<QrSymbol?>(null)
        private set

    var phase by mutableStateOf(SapPairingSession.Phase.AWAITING_INIT)
        private set

    /** Set once the handshake failed on its own (a malformed message, a detected MITM). */
    var failure by mutableStateOf<SapPairingDriver.Outcome?>(null)
        private set

    /** Set once the pairing was closed under this screen (a lock, or the screen's own [close] before its loop
     * stopped): nothing touches the link again, and the screen says the pairing did not complete. */
    var closedUnder by mutableStateOf(false)
        private set

    /** Frames the link delivered inbound so far — a scanning-progress readout, NOT a trust signal. */
    var delivered by mutableIntStateOf(0)
        private set

    val sasReady: Boolean get() = phase == SapPairingSession.Phase.AWAITING_USER_CONFIRM

    /** Attach the shared choreography to the endpoint. Call once, before the first [tick]. */
    fun start() {
        link.attachQr()
        phase = handshake.phase()
        stall.arm(StallPhase.QR_PAIRING)
    }

    /** A frame the camera decoded (analyzer thread). Inert outside the SCAN turn, and once the pairing was closed. */
    fun ingest(frame: ByteArray) {
        if (turn == Turn.SCAN) fence.call(Unit) { link.ingestQr(frame) }
    }

    /** One choreography tick on the display cadence. */
    fun tick(): Boolean {
        if (failure != null || stalled) return false
        return fence.call(null) { tickLive() } ?: standDown()
    }

    // The tick over a live endpoint; the fence turns a close that lands anywhere in it into [standDown].
    private fun tickLive(): Boolean {
        if (link.pumpQr()) {
            delivered++
            handshake.pump()
        }
        val p = handshake.phase()
        val advanced = p != phase
        if (advanced) {
            stall.progress() // only a consumed message moves the phase
            log("phase $phase -> $p (delivered=$delivered, turn=$turn)")
        }
        phase = p
        when (p) {
            SapPairingSession.Phase.AWAITING_CONFIRM ->
                // PAIR_INIT was ACCEPTED and PAIR_ACCEPT is queued: this side's turn to show.
                if (advanced && turn == Turn.SCAN) {
                    turn = Turn.SHOW
                    log("turn SCAN -> SHOW (PAIR_INIT accepted)")
                }

            SapPairingSession.Phase.AWAITING_USER_CONFIRM, SapPairingSession.Phase.PAIRED -> {
                // PAIR_CONFIRM landed: the response to what the carousel was showing. Nothing more to show.
                stall.end()
                clearDisplay()
                return true
            }

            SapPairingSession.Phase.FAILED -> {
                stall.end()
                failure = handshake.failure()
                log.fault("handshake failed: $failure")
                clearDisplay()
                return false
            }

            else -> {}
        }
        if (turn == Turn.SHOW) {
            // displayFrames both shows and steps; handing it the SAME set each tick is the re-show that lets
            // the desktop webcam catch a frame it missed. An empty set (nothing drained yet) clears.
            carousel.displayFrames(link.qrCarousel(), ecc)
            symbol = carousel.current()
        }
        if (stall.check()) log("the desktop consumed nothing for ${stallLimitMs} ms; the pairing stops")
        return false
    }

    /** The user's explicit flip back to scanning: the desktop has read the carousel and is showing its reply. */
    fun flipToScan() {
        if (turn != Turn.SHOW) return
        turn = Turn.SCAN
        log("turn SHOW -> SCAN (user tap)")
        clearDisplay()
    }

    /** The code to compare, or null before the compare step. */
    fun sas(): String? = fence.call(null) { handshake.sas() }.also { if (it == null && fence.isRetired) standDown() }

    /** Set once a confirm threw with the endpoint spent (its record did not land): [retrySave] applies. */
    var recordPending by mutableStateOf(false)
        private set

    suspend fun confirm(peerName: String): SapPairingDriver.Outcome = try {
        handshake.confirm(peerName)
    } catch (t: Throwable) {
        // PAIRED and a throw: the endpoint is spent and the record did not land, so the save can be tried again.
        if (runCatching { handshake.phase() }.getOrNull() == SapPairingSession.Phase.PAIRED) recordPending = true
        throw t
    }

    /** Try the record of a confirm that threw with the endpoint spent once more. Only a landed record
     * ([SapPairingDriver.Outcome.Paired]) clears [recordPending]; another answer or a throw keeps it. */
    suspend fun retrySave(peerName: String): SapPairingDriver.Outcome =
        handshake.retryPersist(peerName).also { if (it is SapPairingDriver.Outcome.Paired) recordPending = false }

    fun reject(): SapPairingDriver.Outcome = handshake.reject()

    /** The VERIFIED peer static, or null before the SAS confirm. Read it BEFORE [close]. */
    fun pinnedPeerStatic(): ByteArray? = runCatching { handshake.pinnedPeerStatic() }.getOrNull()

    /** Give the driver seam back and release the endpoint. Idempotent through the underlying session. */
    fun close() {
        // FIRST: a tick or a camera frame that runs before the screen goes must find the fence retired, not the link
        // detached.
        fence.retire()
        stall.end()
        runCatching { link.detachQr() } // already detached / closed is not an error worth failing a close on
        handshake.close()
    }

    private companion object {
        const val TAG = "QrPairing"
    }

    // The pairing was closed under the screen: end without touching the link, whose endpoint is gone.
    private fun standDown(): Boolean {
        if (!closedUnder) log("the pairing was closed under this screen; the screen stands down")
        closedUnder = true
        carousel.clear()
        symbol = null
        turn = Turn.SCAN
        return false
    }

    private fun clearDisplay() {
        runCatching { link.clearQrCarousel() }
        carousel.clear()
        symbol = null
    }
}
