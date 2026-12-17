package app.airnox.vault.ui.pairing

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.airnox.vault.R
import app.airnox.vault.diag.LogcatSteps
import app.airnox.vault.diag.StepLog
import app.airnox.vault.text.LinkRefused
import app.airnox.vault.text.UiMessage
import app.airnox.vault.device.SapDeviceLooper
import app.airnox.vault.device.SapDeviceLooperHolder
import app.airnox.vault.device.SapPairingDriver
import app.airnox.vault.device.SapSessionManager
import app.airnox.vault.device.SapSessionManagerHolder
import app.airnox.vault.device.SlotBusy
import app.airnox.vault.device.SlotRelease
import app.airnox.vault.transport.BleFrameNotifier
import app.airnox.vault.transport.BleFrameSink
import app.airnox.vault.transport.BleProfile
import app.airnox.vault.transport.SapGattPeripheral
import app.airnox.vault.transport.HostCardUri
import app.airnox.vault.transport.SapPairingSession
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/** Drives a pairing over BLE as the responder. The session opens when a central connects, with the frame size of
 * the negotiated MTU. Every endpoint touch runs on the drive thread. */
class BlePairingController(
    context: Context,
    private val sessions: SapSessionManager,
    private val appPassword: () -> CharArray?,
    private val maxMessageSize: Int,
    // The derived service UUID this pairing advertises under. Required, with no default: there is no fixed UUID to
    // fall back to.
    serviceUuid: UUID,
    // The thread every endpoint touch runs on. Process-scoped in production; a test owns its own so it can
    // drain it deterministically.
    private val device: SapDeviceLooper = SapDeviceLooperHolder.looper,
    // The slot-release seam. Production is the process-scoped holder, whose scope no screen's disposal can
    // cancel; injected, it is what lets a test see WHICH driver this controller hands over.
    private val slot: SlotRelease = SapSessionManagerHolder,
    // TEST-ONLY notify seam, threaded through to the peripheral: the real notifier needs a live
    // BluetoothGattServer, i.e. a radio. Null in production.
    notifierOverride: BleFrameNotifier? = null,
    private val log: StepLog = LogcatSteps(TAG),
    // How long a human decision waits for the drive thread to take it up, and how long, from the press, a confirm
    // the thread has begun is waited for while it saves. Injected only by a test, which cannot afford the
    // production bounds to see what happens after them.
    private val handBackWaitMs: Long = HAND_BACK_WAIT_MS,
    private val savingWaitMs: Long = SAVING_WAIT_MS,
) {
    /** The card the user scanned, bound into the pairing opened on connect: its SAS then needs no comparison
     * ([cardBound]). */
    @Volatile
    var card: HostCardUri.HostCard? = null

    /** Whether the pairing is bound to the scanned card, so the flow confirms it without the compare step. */
    val cardBound: Boolean get() = card != null

    // The live pairing driver, opened on connect and torn down on disconnect. CONFINED TO THE DRIVE THREAD.
    private var driver: SapPairingDriver? = null

    // Latched by close(), on the CALLER's thread, so a callback already queued on the drive thread is refused rather
    // than taking the slot on a controller no screen references — the scoped release means nothing would ever reclaim
    // it.
    private val closed = AtomicBoolean(false)

    // Set on the drive thread the moment an open begins: it tells the disposing thread whether this controller can
    // hold the slot at all.
    @Volatile
    private var everOpened = false

    private val startRequested = AtomicBoolean(false)

    // At most one tick may be queued at a time — see [tick].
    private val tickPending = AtomicBoolean(false)

    var phase by mutableStateOf(SapPairingSession.Phase.AWAITING_INIT)
        private set

    var failure by mutableStateOf<SapPairingDriver.Outcome?>(null)
        private set

    var centralConnected by mutableStateOf(false)
        private set

    var advertising by mutableStateOf(false)
        private set

    var lastError by mutableStateOf<UiMessage?>(null)
        private set

    /** Set once there is nothing more to wait for — the SAS is ready to compare, or the handshake ended. */
    var settled by mutableStateOf(false)
        private set

    /** The SAS to compare, published by [tick] when the handshake reaches the compare step. Read off state
     *  rather than off the driver: the driver is the drive thread's. */
    var sas by mutableStateOf<String?>(null)
        private set

    /** The verified peer static, published by [confirm]. The full static and not the fingerprint, which can be
     * collided. */
    var pinnedPeerStatic by mutableStateOf<ByteArray?>(null)
        private set

    /** Set on the drive thread when a confirm threw with the endpoint spent (its record did not land). */
    var recordPending by mutableStateOf(false)
        private set

    val sasReady: Boolean get() = phase == SapPairingSession.Phase.AWAITING_USER_CONFIRM

    private val peripheral = SapGattPeripheral(
        context,
        object : SapGattPeripheral.Listener {
            override fun onCentralReady(mtu: Int): BleFrameSink? {
                // Marked BEFORE the latch, deliberately: a callback already PAST the check when close()
                // runs would otherwise open a pairing whose release nobody registered.
                everOpened = true
                // A binder-queued CONNECT/MTU pair can land AFTER close() stopped the peripheral (the GATT
                // server callbacks were already posted). Taking the slot then would strand it on a
                // controller no screen references. Refuse the stale callback outright.
                if (closed.get()) return null
                val budget = BleProfile.maxFramePayload(mtu)
                return try {
                    val d = runBlocking {
                        val pw = appPassword()
                            ?: throw LinkRefused(UiMessage.of(R.string.pairing_app_locked))
                        // A previous screen's slot release is asynchronous; wait it out, for a short time, so the
                        // desktop that just connected is not refused as busy.
                        slot.awaitPendingRelease(SlotRelease.DRIVE_THREAD_WAIT_MS)
                        sessions.startPairing(pw, SapPairingSession.Transport.BLE, budget, maxMessageSize, card)
                            ?: throw LinkRefused(SlotBusy.line(sessions))
                    }
                    driver = d
                    phase = d.phase()
                    failure = null
                    centralConnected = true
                    lastError = null
                    log("central ready (mtu=$mtu, budget=$budget)")
                    d.bleSink()
                } catch (t: Throwable) {
                    lastError = UiMessage.ofRefusal(t, R.string.pairing_could_not_open)
                    log.fault("open failed", t)
                    null
                }
            }

            override fun onCentralGone() {
                centralConnected = false
                val d = driver
                // Once the handshake has reached the SAS (AWAITING_USER_CONFIRM), the link has done its job: every
                // frame is exchanged and the SAS is computed, and CONFIRM is a LOCAL decision. Only a disconnect
                // mid-handshake abandons the pairing (and frees the slot so a reconnect can open a fresh one).
                val atOrPastSas = d != null &&
                    (d.phase() == SapPairingSession.Phase.AWAITING_USER_CONFIRM ||
                        d.phase() == SapPairingSession.Phase.PAIRED)
                log("central gone (phase=${d?.phase()}, keepForConfirm=$atOrPastSas)")
                // The tick that reports a failed handshake finds no driver after this, so it is said here.
                if (d != null && d.phase() == SapPairingSession.Phase.FAILED && failure == null) {
                    log.fault("handshake failed: ${runCatching { d.failure() }.getOrNull()}")
                }
                if (d != null && !atOrPastSas) {
                    driver = null
                    // Scoped to d, so a release that runs late no-ops rather than touching a successor.
                    slot.releaseAsync(d)
                }
            }

            // A PAIRING has no record to route to — this desktop is the one being learned, and the SAS is

            // what says who it is. So there is nothing a routing hint could decide here, and one that

            // arrives is ignored rather than acted on.

            override fun needsRoutingHint(): Boolean = false


            override fun onRoutingHint(desktopStatic: ByteArray) = Unit
            override fun desktopNamedBlind(hint: ByteArray): ByteArray? = null


            override fun onError(message: UiMessage) {
                lastError = message
                log("ble error: $message")
            }

            override fun onAdvertising(on: Boolean) {
                advertising = on
            }

            override fun onCentralAttached() = Unit

            // Past setup once the handshake reached its code: the rest is this phone's confirm, not the link's.
            override fun setupComplete(): Boolean {
                val d = driver ?: return false
                val p = d.phase()
                return p == SapPairingSession.Phase.AWAITING_USER_CONFIRM || p == SapPairingSession.Phase.PAIRED
            }
        },
        serviceUuid = serviceUuid,
        notifierOverride = notifierOverride,
        handler = device.handler,
        log = log,
    )

    /** The peripheral, for tests only. */
    internal fun peripheralForTest(): SapGattPeripheral = peripheral

    /** Begin advertising the SAP service, on the drive thread. */
    fun start() {
        if (closed.get() || !startRequested.compareAndSet(false, true)) return
        postDrive("start", onDropped = { startRequested.set(false) }) {
            // Re-checked HERE too: close() can latch between the check above and this runnable, and the
            // teardown is then queued FIRST — so without this we would stop the peripheral and immediately
            // start it again, leaving a GATT server and an advertisement (setTimeout(0)) airing forever.
            if (closed.get()) return@postDrive
            val started = peripheral.start()
            advertising = started
            log("start attempt: ${if (started) "advertising" else "refused"}")
            if (!started) startRequested.set(false)
        }
    }

    /** Observe the handshake on the screen's cadence (frames are driven by the peripheral). */
    fun tick() {
        if (!tickPending.compareAndSet(false, true)) return
        postDrive("tick", onDropped = { tickPending.set(false) }) {
            tickPending.set(false)
            if (failure != null) {
                settled = true
                return@postDrive
            }
            val d = driver ?: return@postDrive
            val p = d.phase()
            if (p != phase) log("phase $phase -> $p (connected=$centralConnected)")
            phase = p
            when (p) {
                SapPairingSession.Phase.AWAITING_USER_CONFIRM, SapPairingSession.Phase.PAIRED -> {
                    // The SAS is read HERE, on the thread that owns the endpoint, and published for the
                    // screen — which is what lets the compare step be a plain state read.
                    val code = runCatching { d.sas() }.getOrNull()
                    if (code == null) {
                        // SETTLING WITHOUT ONE WOULD DEAD-END THE SCREEN: the poll loop exits on `settled`
                        // and never runs again, and the compare step refuses a null SAS — so the user would
                        // sit on "completing the secure handshake…" for good with only Cancel. Say so.
                        log.fault("the handshake reached the compare step but no SAS could be read")
                        lastError = UiMessage.of(R.string.pairing_no_sas_readable)
                        failure = SapPairingDriver.Outcome.NotConfirmed
                        endWindowOnFailure()
                    } else {
                        sas = code
                    }
                    settled = true
                }
                SapPairingSession.Phase.FAILED -> {
                    failure = d.failure()
                    log.fault("handshake failed: $failure")
                    endWindowOnFailure()
                    settled = true
                }
                else -> Unit
            }
        }
    }

    /** A failed pairing ends the window: nothing watches this step any more (its tick loop stops on [settled]), so
     * a desktop that connected again would open a pairing nobody confirms. */
    private fun endWindowOnFailure() {
        runCatching { peripheral.stop() }
        advertising = false
        centralConnected = false
        log("the pairing failed: the peripheral stopped")
    }

    /** The user CONFIRMED the SAS matched: finish the handshake and durably record the peer. */
    suspend fun confirm(peerName: String): SapPairingDriver.Outcome {
        val out = CompletableDeferred<SapPairingDriver.Outcome>()
        // Taken ONCE, by whichever side moves first: the drive thread beginning the confirm, or the caller giving
        // up on a confirm that has not begun. A confirm the caller already reported as not answered must never
        // record a pairing later, behind a screen that said it failed.
        val taken = AtomicBoolean(false)
        val queued = postDrive("confirm") {
            if (!taken.compareAndSet(false, true)) {
                log("confirm abandoned: its caller stopped waiting before it began; nothing recorded")
                return@postDrive
            }
            val d = driver
            if (d == null) {
                out.complete(SapPairingDriver.Outcome.NotConfirmed)
                return@postDrive
            }
            try {
                val outcome = try {
                    runBlocking { d.confirm(peerName) }
                } catch (t: Throwable) {
                    // PAIRED and a throw: the endpoint is spent and the record did not land, so [retrySave] applies.
                    recordPending = runCatching { d.phase() == SapPairingSession.Phase.PAIRED }.getOrDefault(false)
                    throw t
                }
                pinnedPeerStatic = runCatching { d.pinnedPeerStatic() }.getOrNull()
                log("confirm -> $outcome")
                // ...AND TELL THE DESKTOP before anything lets go of the link: the endpoint SEALED a PAIR_CONFIRMED
                // when the phase moved, and every other path into the frame pump is reactive while the desktop waits
                // on a link held open for a human; unflushed, the desktop would say "your device closed the link".
                peripheral.serviceOutbound()
                out.complete(outcome)
            } catch (t: Throwable) {
                // PROPAGATED, never flattened into NotConfirmed. SapPairingDriver.confirm THROWS when the durable
                // persist fails and is explicit that this must never be reported as success — [retrySave] re-drives
                // it, and it needs the endpoint still open.
                log.fault("confirm threw", t)
                out.completeExceptionally(t)
            }
        }
        if (!queued) return SapPairingDriver.Outcome.NotConfirmed
        // BOUNDED like every other wait around this slot: the drive thread is shared and its own doc says a
        // caller must not assume a post runs promptly. A confirm that never answers would hold the wizard's
        // `busy` flag for good, disabling the very buttons the user needs.
        withTimeoutOrNull(handBackWaitMs) { out.await() }?.let { return it }
        if (taken.compareAndSet(false, true)) {
            throw LinkRefused(UiMessage.of(R.string.pairing_confirm_not_answered))
        }
        // Begun: the endpoint is spent and the record is being saved, which nothing here can stop. Waited for up
        // to the outer bound from the press; past it the screen says the record may still land.
        return withTimeoutOrNull(savingWaitMs - handBackWaitMs) { out.await() }
            ?: throw LinkRefused(UiMessage.of(R.string.pairing_confirm_still_saving))
    }

    /** Try the record once more after [confirm] threw with the endpoint spent ([recordPending]), on the drive
     * thread as the confirm. Waits up to the saving bound: the endpoint is already spent, so a record that lands
     * later is still the right one. */
    suspend fun retrySave(peerName: String): SapPairingDriver.Outcome {
        val out = CompletableDeferred<SapPairingDriver.Outcome>()
        val queued = postDrive("retry save") {
            val d = driver
            if (d == null) {
                out.complete(SapPairingDriver.Outcome.NotConfirmed)
                return@postDrive
            }
            try {
                val outcome = runBlocking { d.retryPersist(peerName) }
                if (outcome is SapPairingDriver.Outcome.Paired) recordPending = false
                pinnedPeerStatic = runCatching { d.pinnedPeerStatic() }.getOrNull()
                log("retry save -> $outcome")
                peripheral.serviceOutbound()
                out.complete(outcome)
            } catch (t: Throwable) {
                log.fault("retry save threw", t)
                out.completeExceptionally(t)
            }
        }
        if (!queued) return SapPairingDriver.Outcome.NotConfirmed
        return withTimeoutOrNull(savingWaitMs) { out.await() }
            ?: throw LinkRefused(UiMessage.of(R.string.pairing_confirm_still_saving))
    }

    /** The user reported the codes DIFFERED: the handshake is abandoned and NOTHING is recorded. */
    suspend fun reject(): SapPairingDriver.Outcome {
        val out = CompletableDeferred<SapPairingDriver.Outcome>()
        val queued = postDrive("reject") {
            // SapPairingDriver.reject() throws when a failed pairing reports no error. A rejection that
            // answered nothing would suspend its caller forever and, through `serialize`, wedge the whole
            // controller — so the promise is kept either way.
            try {
                val outcome = driver?.reject() ?: SapPairingDriver.Outcome.NotAtCompareStep
                log("reject -> $outcome")
                // The same flush for the other verdict: the desktop ends its pairing on the sealed rejection instead
                // of waiting. Nothing was recorded here.
                peripheral.serviceOutbound()
                out.complete(outcome)
            } catch (t: Throwable) {
                log.fault("reject threw", t)
                out.completeExceptionally(t)
            }
        }
        if (!queued) return SapPairingDriver.Outcome.NotAtCompareStep
        return withTimeoutOrNull(handBackWaitMs) { out.await() }
            ?: SapPairingDriver.Outcome.NotConfirmed
    }

    /** Stops advertising, drops any central and gives the endpoint up. Idempotent and non-blocking: the teardown
     * is queued on the drive thread, and the returned promise says when the slot is free. */
    fun close(): Deferred<Any?> {
        val handoff = CompletableDeferred<Any?>()
        if (!closed.compareAndSet(false, true)) {
            handoff.complete(null) // a second close owns nothing; the first one's promise is the live one
            return handoff
        }
        if (everOpened) slot.releaseAsyncOnHandoff(handoff)
        val queued = device.post { teardownOnDrive(handoff) }
        if (!queued) tearDownOffTheDeadLooper(handoff)
        return handoff
    }

    /** The teardown of last resort, when the drive thread's looper is gone (a closed test instance; production
     * never quits its). */
    private fun tearDownOffTheDeadLooper(handoff: CompletableDeferred<Any?>) {
        if (!device.awaitDead(DEAD_LOOPER_JOIN_MS)) {
            // Still draining, or wedged. Touching the endpoint from here would race it, so the honest
            // outcome is to say nothing was torn down rather than to corrupt what is.
            log.fault("the drive thread neither accepts work nor finishes; the endpoint was NOT torn down")
            handoff.complete(null)
            return
        }
        log("the drive thread is gone; tearing down on the caller's thread")
        teardownOnDrive(handoff)
    }

    /** The teardown itself. Drive thread, except on the dead-looper fallback in [close]. */
    private fun teardownOnDrive(handoff: CompletableDeferred<Any?>) {
        try {
            advertising = false
            runCatching { peripheral.stop() }
        } finally {
            val d = driver
            driver = null
            handoff.complete(d)
        }
    }

    /** Queue [block] on the drive thread, and SAY SO IF IT NEVER RUNS. A dropped post is only reachable on a
     * closed looper (a test owns one; production never quits its), but the silent failures it would produce are
     * the worst kind — a confirm that answers nothing, a tick that never publishes [settled]. */
    private fun postDrive(what: String, onDropped: () -> Unit = {}, block: () -> Unit): Boolean {
        // FENCED.
        val fenced = {
            try {
                block()
            } catch (t: Throwable) {
                log.fault("\"$what\" failed on the drive thread", t)
                lastError = UiMessage.ofRefusal(t, R.string.pairing_step_failed)
            }
        }
        if (device.post(fenced)) return true
        onDropped()
        log.fault("the drive thread is gone; \"$what\" was dropped")
        lastError = UiMessage.of(R.string.pairing_step_dropped)
        return false
    }


    internal companion object {
        private const val TAG = "BlePairing"

        /** How long the dead-looper fallback waits for the drive thread to actually finish. */
        private const val DEAD_LOOPER_JOIN_MS = 2_000L

        /** How long a human decision waits for the drive thread to answer it. Generous next to the work
         *  itself (a native confirm plus a roster write), short enough that a wedged thread surfaces. */
        const val HAND_BACK_WAIT_MS = 15_000L

        /** How long, from the press, a confirm the drive thread has begun is waited for while it saves the peer.
         *  The save itself has no bound of its own (the roster's lock and one sealed write). */
        const val SAVING_WAIT_MS = 45_000L
    }
}
