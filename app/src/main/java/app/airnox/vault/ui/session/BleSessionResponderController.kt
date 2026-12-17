package app.airnox.vault.ui.session

import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.airnox.vault.R
import app.airnox.vault.diag.LogcatSteps
import app.airnox.vault.diag.StepLog
import app.airnox.vault.text.LinkRefused
import app.airnox.vault.text.UiMessage
import app.airnox.vault.device.OutboundFlush
import app.airnox.vault.device.PeerStallWatch
import app.airnox.vault.device.RetiredDriverFence
import app.airnox.vault.device.SapDeviceLooper
import app.airnox.vault.device.SapDeviceLooperHolder
import app.airnox.vault.device.SapSessionDriver
import app.airnox.vault.device.SapSessionManager
import app.airnox.vault.device.SapSessionManagerHolder
import app.airnox.vault.device.SessionParams
import app.airnox.vault.device.SlotRelease
import app.airnox.vault.device.SlotBusy
import app.airnox.vault.device.StallPhase
import app.airnox.vault.transport.BleFrameNotifier
import app.airnox.vault.transport.BlindHintKey
import app.airnox.vault.transport.BleFrameSink
import app.airnox.vault.transport.BleProfile
import app.airnox.vault.transport.DesktopPin
import app.airnox.vault.transport.OutboundMark
import app.airnox.vault.transport.SapGattPeripheral
import app.airnox.vault.transport.SapSession
import app.airnox.vault.ui.shell.DeviceStatusHolder
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/** Drives an operational session over BLE: it advertises the service and moves frames between a paired desktop and
 * a live [SapSession], which holds every signature for a human. The desktop is named before it advertises. */
class BleSessionResponderController(
    context: Context,
    private val sessions: SapSessionManager,
    private val appPassword: () -> CharArray?,
    // WHICH desktop this responder answers as. Normally already decided (one paired desktop, or a card that
    // named one); a card-free phone with several may still be waiting to be named by a routing hint, and
    // then the peripheral holds the endpoint closed until [DesktopPin.accept] takes one.
    private val pin: DesktopPin,
    // What a blind routing hint on this connection is resolved under (the card-free bucket); null: none is.
    private val blindHint: BlindHintKey? = null,
    private val maxMessageSize: Int = SessionParams.MAX_MESSAGE_SIZE,
    // The derived service UUID this session advertises under, by which the desktop finds its record of this phone.
    // Required, with no default: there is no fixed UUID.
    serviceUuid: UUID,
    // The thread every endpoint touch runs on — see the class doc. Process-scoped in production; a test
    // owns its own so it can drain it deterministically.
    private val device: SapDeviceLooper = SapDeviceLooperHolder.looper,
    // The slot-release seam. Production is the process-scoped holder, whose scope no screen's disposal can
    // cancel; injected, it is what lets a test see WHICH driver this controller hands over — with a manager
    // that is not the holder's, a release through the holder is a documented no-op and proves nothing.
    private val slot: SlotRelease = SapSessionManagerHolder,
    // Test only: stands in for the notifier, which needs a radio. Null in production.
    notifierOverride: BleFrameNotifier? = null,
    // Who hears about a held request whether or not a screen draws it ([HeldRequestWatch]), and whether the app must
    // lock instead of holding one. The card-routed screen passes the notifier and the background lock; others nothing.
    announcer: HeldRequestAnnouncer = HeldRequestAnnouncer.NONE,
    private val heldLock: HeldRequestLock = HeldRequestLock.NEVER,
    // The monotonic clock the held deadlines count on; the screens count on the same one.
    private val nowMs: () -> Long = { SystemClock.elapsedRealtime() },
    // How long a central has to finish its handshake before the peripheral drops it; a test passes less.
    setupDeadlineMs: Long = SapGattPeripheral.SETUP_DEADLINE_MS,
    // How long the desktop may stay silent in each phase before the phone ends the link; a test passes less.
    private val stallLimitMs: (StallPhase) -> Long = StallPhase::limitMs,
    private val log: StepLog = LogcatSteps(TAG),
) {
    // The deadline of every held request, kept here so it runs while nothing is drawn. DRIVE THREAD.
    private val watch = HeldRequestWatch(announcer)

    // The live session driver, opened on connect and torn down on disconnect. CONFINED TO THE DRIVE THREAD:
    // every read and write below is inside a block that runs there, which is what keeps the single-owner
    // contract of a driver that is explicitly not thread-safe.
    private var driver: SapSessionDriver? = null

    // The lock's fence over [driver], set with it: a lock closes the driver off this thread ([LockFlush.retire]),
    // and every touch below goes through the fence so a touch that loses that race stands down. DRIVE THREAD.
    private var fence = RetiredDriverFence()

    // Latched once this controller locked the app for staying away past the auto-lock time: one lock. DRIVE THREAD.
    private var awayLocked = false

    // Latched by close(), on the CALLER's thread, so a callback already queued on the drive thread is refused before
    // it pays for an unseal nobody will use.
    private val closed = AtomicBoolean(false)

    // Guards the idempotence of start(): the effect that calls it lives inside the Bluetooth permission gate,
    // which re-reads its grant on every resume. Not the same question as [advertising], which is the RESULT
    // and only lands once the drive thread has run.
    private val startRequested = AtomicBoolean(false)

    // The desktop's silence, ticked and never scheduled: the link's (the wait for a central, then its writes) and the
    // session's (a message consumed). A fresh watch per window, since a watch latches once it fires. DRIVE THREAD.
    private var linkStall = stallWatch(null)
    private var sessionStall = stallWatch(null)
    // The phase the link window counts and when it began, the inbound stamp the last tick saw, and whether a held
    // request paused both.
    private var linkPhase: StallPhase? = null
    private var linkSinceMs = 0L
    // The wait a central interrupted when its session opened ([linkPhase] and [linkSinceMs] then): its drop before the
    // handshake finished restores it. Null: there was none. DRIVE THREAD.
    private var waitBeforeCentral: Pair<StallPhase, Long>? = null
    private var seenInboundAt = 0L
    private var heldPaused = false

    // At most one tick may be queued at a time — see [tick].
    private val tickPending = AtomicBoolean(false)

    // Set on the drive thread the moment an open begins: it tells the disposing thread whether this controller can
    // hold the slot at all.
    @Volatile
    private var everOpened = false

    /** The held request and the human decision over it. Non-null [DeviceConfirmState.request] = show the screen. */
    var confirm by mutableStateOf<DeviceConfirmState?>(null)
        private set

    /** The held address verification and the human look over it; built with [confirm], torn down with it. */
    var verify by mutableStateOf<DeviceVerifyState?>(null)
        private set

    var phase by mutableStateOf(SapSession.Phase.SETUP)
        private set

    /** Set once the session is TERMINAL — the desktop closed it after its reads, or it failed — so there is
     * nothing more to serve and the screen's tick loop can stop. */
    var terminal by mutableStateOf(false)
        private set

    var centralConnected by mutableStateOf(false)
        private set

    /** A central is on the link: it touched the SAP service, whether or not its session has opened yet (the ~1 s
     * open, or the wait for a routing hint). What a bucket roll must not cut; the peripheral's setup deadline
     * bounds it. */
    var linkUp by mutableStateOf(false)
        private set

    var advertising by mutableStateOf(false)
        private set

    var lastError by mutableStateOf<UiMessage?>(null)
        private set

    /** Whether a desktop has found this phone on this controller's advertisement. One that connected at all holds
     * this phone's record, so pairing again is not offered. */
    var desktopFound by mutableStateOf(false)
        private set

    /** Set when a decision was recorded but the transport could not carry it to the desktop. */
    var deliveryFailed by mutableStateOf(false)
        private set

    // The outbound frame count a flushed answer is sent at, while the stack has not yet reported it. Drive thread.
    private var awaitedFrames: Long? = null

    /** How many times a desktop's link went away while the session had not ended: a drop with no SESSION_CLOSE
     * before it. */
    var linksLost by mutableStateOf(0)
        private set

    /** The phase whose limit the desktop's silence ran past, null while none has. */
    var stalled by mutableStateOf<StallPhase?>(null)
        private set

    /** Whether a session on this controller released a signature: a person approved and a signed answer was sealed
     * for the desktop. An ending this phone cannot explain must then not invite signing again, since the desktop
     * may hold the signature already. Never cleared; a re-armed responder is a new controller. */
    var releasedSignature by mutableStateOf(false)
        private set

    /** Whether the session that went terminal here served a sync's final read ([SapSessionDriver.syncCued]). */
    var syncFinished by mutableStateOf(false)
        private set

    /** What this controller holds for a person right now ([HeldFacts]). Snapshot reads: a composition observes it. */
    internal val heldFacts: HeldFacts
        get() = HeldFacts(
            heldQuestion = confirm?.request != null || verify?.request != null,
            heldFault = confirm?.fault != null || verify?.fault != null,
            outcomeNotice = confirm?.decision != null || verify?.outcome != null,
            deliveryFailed = deliveryFailed,
        )

    private val peripheral = SapGattPeripheral(
        context,
        object : SapGattPeripheral.Listener {
            override fun onCentralReady(mtu: Int): BleFrameSink? {
                // Marked BEFORE the latch, deliberately: a callback already PAST the check when close()
                // runs would otherwise open a session whose release nobody registered.
                everOpened = true
                if (closed.get() || awayLocked) { // a binder-queued CONNECT/MTU pair landing after close() or a lock
                    refused()
                    return null
                }
                // An ENDED endpoint serves nobody: a session opened here would answer reads while no loop is left to
                // show its signing requests. The peripheral is being stopped; this refuses a callback queued before.
                if (terminal) {
                    log("central refused: this session has ended")
                    refused()
                    return null
                }
                desktopFound = true
                val budget = BleProfile.maxFramePayload(mtu)
                return try {
                    val pw = appPassword() ?: throw LinkRefused(SessionParams.LOCKED)
                    val flush = LockFlush()
                    val d = runBlocking {
                        // The previous screen's slot release is asynchronous; wait it out, for a short time, so the
                        // desktop that just reconnected is not refused as busy.
                        slot.awaitPendingRelease(SlotRelease.DRIVE_THREAD_WAIT_MS)
                        sessions.open(
                            appPassword = pw,
                            connectedStatic = pin.chosen()
                                ?: throw LinkRefused(SessionParams.NOT_PAIRED),
                            transport = SapSession.Transport.BLE,
                            schemaMin = SessionParams.SCHEMA_MIN,
                            schemaMax = SessionParams.SCHEMA_MAX,
                            maxFramePayload = budget,
                            maxMessageSize = maxMessageSize,
                            // What the LOCK path flushes through. It belongs to this session, so the
                            // manager drops it with the slot and a lock can never push frames for a
                            // driver this transport has stopped serving.
                            outboundFlush = flush,
                        ) ?: throw LinkRefused(SlotBusy.line(sessions))
                    }
                    driver = d
                    fence = flush.fence
                    confirm = DeviceConfirmState(d, d.journal, log)
                    verify = DeviceVerifyState(d, d.journal, log)
                    phase = d.phase()
                    centralConnected = true
                    lastError = null
                    // A failed flush belongs to the session it happened in. Left standing, the Danger card
                    // ("could not be sent to the desktop — reconnect and it can ask again") would greet the
                    // user on the healthy session they reconnected to do exactly that.
                    deliveryFailed = false
                    awaitedFrames = null
                    // The desktop's silence counts from here: on the link (any write) and in the session (a message).
                    val interrupted = linkPhase?.takeIf { it != StallPhase.BLE_LINK_SILENT }
                    waitBeforeCentral = interrupted?.let { it to linkSinceMs }
                    armLink(StallPhase.BLE_LINK_SILENT)
                    armSession()
                    log("central ready (mtu=$mtu, budget=$budget): session endpoint open, handshake next")
                    sessionSink(d, flush.fence)
                } catch (t: Throwable) {
                    lastError = UiMessage.ofRefusal(t, R.string.session_could_not_open_session)
                    refused()
                    log.fault("open failed", t)
                    null
                }
            }

            // A refused central is dropped without onCentralGone: its link and any name it gave go here.
            private fun refused() {
                linkUp = false
                pin.release()
            }

            override fun onCentralGone() = centralLeft("central gone", awaitReturn = true)

            override fun needsRoutingHint(): Boolean = pin.needsHint()

            override fun onRoutingHint(desktopStatic: ByteArray) {
                // A name this phone is not paired with leaves the pin unset and the endpoint shut: refusing on the
                // wire would answer a question nothing authenticated asked.
                when {
                    pin.accept(desktopStatic) -> log("the central named a desktop this phone is paired with")
                    pin.knows(desktopStatic) -> log("the central named another paired desktop than the pinned one — ignored")
                    else -> log("the central named a desktop this phone does not know — ignored")
                }
            }

            override fun desktopNamedBlind(hint: ByteArray): ByteArray? =
                blindHint?.let { key -> pin.namedBy(hint, key::index) }

            override fun onError(message: UiMessage) {
                lastError = message
                log("ble error: $message")
            }

            override fun onAdvertising(on: Boolean) {
                advertising = on
            }

            override fun onCentralAttached() {
                linkUp = true
            }

            override fun setupComplete(): Boolean {
                val d = driver ?: return false
                return fence.call(false) { d.phase() != SapSession.Phase.SETUP }
            }
        },
        serviceUuid = serviceUuid,
        notifierOverride = notifierOverride,
        setupDeadlineMs = setupDeadlineMs,
        handler = device.handler,
        onFramesSent = ::onFramesSent,
        log = log,
    )

    /** The peripheral, for tests only. */
    internal fun peripheralForTest(): SapGattPeripheral = peripheral

    /** Ends the session; for tests only. */
    internal fun endForTest() {
        terminal = true
    }

    /** A delivery failure with no session behind it; for tests only. */
    internal fun failDeliveryForTest() {
        deliveryFailed = true
    }

    /** A link lost with no goodbye; for tests only. */
    internal fun linkLostForTest() {
        linksLost++
    }

    /** A signature released on this controller; for tests only. */
    internal fun signedForTest() {
        releasedSignature = true
    }

    /** A session past its handshake; for tests only. */
    internal fun openedForTest() {
        phase = SapSession.Phase.OPERATIONAL
    }

    /** The desktop's silence running past [phase]'s limit; for tests only. */
    internal fun stallForTest(phase: StallPhase) {
        postDrive("stallForTest") { onStalled(phase) }
    }

    /** Whether [close] has run; for tests only. */
    internal fun closedForTest(): Boolean = closed.get()

    /** The lock's flush; for tests only. */
    internal fun lockFlushForTest(): OutboundFlush = LockFlush()

    /** How a device lock gets the answer it sealed out of this phone. Bounded: past the bound the manager closes
     * anyway and the desktop falls back on its own deadline. */
    private inner class LockFlush : OutboundFlush {
        val fence = RetiredDriverFence()

        override suspend fun flush(): Boolean {
            val flushed = CompletableDeferred<Boolean>()
            val queued = device.post {
                // serviceOutbound NEVER throws — it reports a failed drive as false and tells the listener —
                // so the promise below is always kept and the bound is never paid for a block that ran.
                val carried = peripheral.serviceOutbound()
                log("lock flush: ${if (carried) "carried what was sealed" else "nothing left to carry"}")
                flushed.complete(carried)
            }
            return if (!queued) {
                // NAMED, because in a log a lock that COULD NOT send and a lock that had nothing to send look
                // the same, and only one of them is a drive thread that had already gone.
                log.fault("lock flush gave up: the drive thread is gone")
                false
            } else {
                val carried = withTimeoutOrNull(LOCK_FLUSH_BOUND_MS) { flushed.await() }
                if (carried == null) log.fault("lock flush gave up: the drive thread is busy")
                carried == true
            }
        }

        override fun retire(cause: OutboundFlush.Cause) {
            fence.retire()
            postDrive("lockRetired") { onLockRetired(fence, cause) }
        }
    }

    /** A lock or an unpair ([cause]) closed the session behind [retired]: what is held ends as LOCKED for a lock
     * (the lock answered it so) and as CLOSED for an unpair (nothing locked), then drop the driver, take the held
     * screens down and stop the peripheral, so nothing is advertised for a session that no longer exists. */
    private fun onLockRetired(retired: RetiredDriverFence, cause: OutboundFlush.Cause) {
        if (fence !== retired) return
        endStallWatches()
        val unpaired = cause == OutboundFlush.Cause.UNPAIR
        watch.endAll(if (unpaired) HeldEnd.CLOSED else HeldEnd.LOCKED)
        driver = null
        confirm?.linkLost()
        verify?.linkLost()
        syncHeld()
        runCatching { peripheral.stop() }
        advertising = false
        centralConnected = false
        linkUp = false
        log("the ${if (unpaired) "unpair" else "lock"} closed the session: the peripheral stopped")
    }

    /** The BLE frame sink over the active session [d]. Its pump goes through the manager, never straight to the
     * endpoint: every pump has to advance the durable replay floor, serialized against a lock. */
    private fun sessionSink(d: SapSessionDriver, f: RetiredDriverFence): BleFrameSink = object : BleFrameSink {
        override fun deliverInbound(frame: ByteArray) = f.call(Unit) { d.deliverInbound(frame) }
        override fun pump(): Int = f.call(0) { runBlocking { sessions.pump(d) } }.also { served ->
            // The only signal there is that a sync is HAPPENING: the protocol has no "a sync is running" message — a
            // sync is a series of ordinary requests — so the workspace's status line is driven by the fact that
            // requests are being answered.
            if (served > 0) {
                DeviceStatusHolder.markServed()
                sessionStall.progress()
            }
        }
        override fun takeOutbound(): ByteArray? = f.call(null) { d.takeOutbound() }
        override fun inboundDepth(): Int = f.call(0) { d.inboundSize() }
    }

    /** Begins advertising the SAP service on the drive thread; the outcome lands in [advertising] (a failure in
     * [lastError]) so the caller never waits for a radio. */
    fun start() {
        if (closed.get() || !startRequested.compareAndSet(false, true)) return
        postDrive("start") {
            // Checked here too: [close] can latch between the check above and this runnable, and the peripheral would
            // then start again with nothing left to stop it.
            if (closed.get()) return@postDrive
            val started = peripheral.start()
            advertising = started
            log("start attempt: ${if (started) "advertising" else "refused"}")
            if (!started) startRequested.set(false)
        }
    }

    /** Wait at most [phase]'s limit for a desktop to connect: [StallPhase.BLE_CARD_UNANSWERED] on the card-routed
     * screen, [StallPhase.SYNC_AFTER_GRANT] after "Share and sync". */
    fun awaitCentral(phase: StallPhase, sinceMs: Long? = null) {
        postDrive("awaitCentral") {
            if (closed.get() || terminal || linkUp || centralConnected || linkPhase == phase) return@postDrive
            if (stalled == phase) stalled = null
            armLink(phase, sinceMs ?: nowMs())
        }
    }

    /** The screen stopped waiting for [phase] (the person left the wait after "Share and sync"): its window ends,
     * so the next [awaitCentral] for it starts a whole one. */
    fun endAwait(phase: StallPhase) {
        postDrive("endAwait") {
            if (waitBeforeCentral?.first == phase) waitBeforeCentral = null
            if (linkPhase != phase) return@postDrive
            linkStall.end()
            linkPhase = null
        }
    }

    /** Observe the session on the screen's cadence (frames are driven by the peripheral). */
    fun tick() {
        if (!tickPending.compareAndSet(false, true)) return
        postDrive("tick", onDropped = { tickPending.set(false) }) {
            tickPending.set(false)
            if (lockIfAwayTooLong()) return@postDrive
            if (stallDecided()) return@postDrive
            val d = driver ?: return@postDrive
            val p = fence.call(null) { d.phase() } ?: return@postDrive
            if (p != phase) {
                val line = "phase $phase -> $p (connected=$centralConnected)"
                if (p == SapSession.Phase.FAILED) log.fault(line) else log(line)
            }
            phase = p
            if (p.isTerminal()) {
                // No decision can reach a spent endpoint, so the confirm screen must come down — but the
                // DECISION stays: a signature approved a moment before the desktop closed the session is
                // exactly the case where the user most needs to read "Signed on this device".
                confirm?.linkLost()
                verify?.linkLost()
                syncHeld()
                syncFinished = d.syncCued
                terminal = true
                stopEnded()
                return@postDrive
            }
            confirm?.refresh()
            verify?.refresh()
            enforceHeldDeadlines()
        }
    }

    /** Whether the desktop's silence ended this link, decided before anything reads the session: the waits for a
     * central have no driver. */
    private fun stallDecided(): Boolean {
        if (closed.get() || terminal || awayLocked) return false
        if (watch.holdsAny) {
            linkStall.pause()
            sessionStall.pause()
            heldPaused = true
            return false
        }
        if (heldPaused) {
            heldPaused = false
            if (centralConnected) armLink(StallPhase.BLE_LINK_SILENT)
            if (driver != null) armSession()
        }
        val inbound = peripheral.lastInboundAtMs()
        if (inbound != seenInboundAt) {
            seenInboundAt = inbound
            linkStall.progress()
        }
        linkStall.check()
        sessionStall.check()
        return terminal
    }

    /** The desktop stayed silent past [phase]'s limit. An unstarted sync after a grant only says so: the screen
     * leaves and this responder stays findable. */
    private fun onStalled(phase: StallPhase) {
        log("the desktop stayed silent past the ${phase.name} limit")
        if (phase == StallPhase.SYNC_AFTER_GRANT) {
            linkPhase = null
            stalled = phase
            return
        }
        endStallWatches()
        stalled = phase
        terminal = true
        close()
    }

    // A fresh watch armed for [phase] (none: inert until replaced), deciding on this controller's clock. Drive thread.
    private fun stallWatch(phase: StallPhase?, sinceMs: Long = nowMs()): PeerStallWatch =
        PeerStallWatch(nowMs, { _, _ -> {} }, ::onStalled, stallLimitMs).also { w -> phase?.let { w.arm(it, sinceMs) } }

    private fun armLink(phase: StallPhase, sinceMs: Long = nowMs()) {
        linkStall.end()
        linkStall = stallWatch(phase, sinceMs)
        linkPhase = phase
        linkSinceMs = sinceMs
    }

    // A central left before its handshake finished: the wait it interrupted goes on from where it began, or none runs.
    private fun restoreWaitBeforeCentral() {
        val before = waitBeforeCentral
        waitBeforeCentral = null
        if (before != null) {
            armLink(before.first, before.second)
        } else {
            linkStall.end()
            linkPhase = null
        }
    }

    private fun armSession() {
        sessionStall.end()
        sessionStall = stallWatch(StallPhase.BLE_SESSION_IDLE)
    }

    private fun endStallWatches() {
        linkStall.end()
        sessionStall.end()
        linkPhase = null
    }

    /** The screen for [token] was shown at [openedAtMs] with a decision window of [windowMs]: from now on its
     * deadline is that window's end, no longer the open-by bound. */
    fun opened(kind: HeldKind, token: Long, openedAtMs: Long, windowMs: Long) {
        postDrive("opened") { watch.opened(kind, token, openedAtMs, windowMs) }
    }

    /** Tell the watch what the two states hold now. Drive thread. */
    private fun syncHeld() {
        val now = nowMs()
        watch.observe(HeldKind.SIGNATURE, confirm?.request?.token, now)
        watch.observe(HeldKind.VERIFY, verify?.request?.token, now)
    }

    /** Decline what nobody answered in time, and lock instead when the auto-lock time has passed while the app was
     * away (the lock seals ERROR(wallet_locked) for what is held, [SapSessionManager.closeForLock]). */
    private fun enforceHeldDeadlines() {
        syncHeld()
        if (!watch.holdsAny) return
        val now = nowMs()
        if (!awayLocked && heldLock.due(now)) {
            awayLocked = true
            log("a request is held after the auto-lock time: locking")
            watch.endAll(HeldEnd.LOCKED)
            heldLock.lockNow()
            return
        }
        for ((kind, token) in watch.expired(now)) {
            log("a held ${kind.name.lowercase()} was not answered in time")
            when (kind) {
                HeldKind.SIGNATURE -> expireOnDrive(token, unopened = !watch.wasOpened(kind, token))
                HeldKind.VERIFY -> if (verify?.request?.token == token) abandonVerifyOnDrive(SapSession.FailReason.TIMED_OUT)
            }
        }
    }

    /** The app stayed away past the auto-lock time with NOTHING held: stop answering and lock, as the host would
     * on its return. A held request takes [enforceHeldDeadlines]' path instead, which ends it as LOCKED. An open
     * session is stopped by the lock itself ([onLockRetired]); with none, the peripheral is stopped here. */
    private fun lockIfAwayTooLong(): Boolean {
        if (awayLocked || !heldLock.due(nowMs())) return false
        syncHeld()
        if (watch.holdsAny) return false
        awayLocked = true
        endStallWatches()
        log("the app stayed away past the auto-lock time: locking, and this phone stops being findable")
        if (driver == null) {
            runCatching { peripheral.stop() }
            advertising = false
            centralConnected = false
            linkUp = false
        }
        heldLock.lockNow()
        return true
    }

    /** Decline [token] for want of an answer and put the SIGN_REJECT on the wire; [unopened] when its screen was
     * never shown before its open-by deadline. */
    private fun expireOnDrive(token: Long, unopened: Boolean = false) {
        val held = confirm ?: return
        if (unopened) held.expireUnopened(token) else held.expire(token)
        flushAfterDecision()
        val why = if (held.decision == DeviceConfirmState.Decision.TIMED_OUT) HeldEnd.TIMED_OUT else HeldEnd.CLOSED
        watch.end(HeldKind.SIGNATURE, token, why)
    }

    /** Leave the held address unanswered with [reason] and put the answer on the wire. Drive thread. */
    private fun abandonVerifyOnDrive(reason: SapSession.FailReason) {
        val held = verify ?: return
        val token = held.request?.token
        val abandoned = held.abandon(reason)
        if (abandoned) flushAfterDecision()
        if (token != null) {
            val timedOut = abandoned && reason == SapSession.FailReason.TIMED_OUT
            watch.end(HeldKind.VERIFY, token, if (timedOut) HeldEnd.TIMED_OUT else HeldEnd.CLOSED)
        }
    }

    /** Relay the human APPROVAL of [token] and put the sealed signature on the wire. */
    fun approve(token: Long) {
        postDrive("approve") {
            val held = confirm ?: return@postDrive
            held.approve(token)
            if (held.decision == DeviceConfirmState.Decision.SIGNED) releasedSignature = true
            flushAfterDecision()
            syncHeld()
        }
    }

    /** Relay the human REJECTION of [token] and put the sealed SIGN_REJECT on the wire. */
    fun reject(token: Long) {
        postDrive("reject") {
            val held = confirm ?: return@postDrive
            held.reject(token)
            flushAfterDecision()
            syncHeld()
        }
    }

    /** Relay the confirm screen's own deadline for [token] and put the sealed SIGN_REJECT on the wire. */
    fun expire(token: Long) {
        postDrive("expire") { expireOnDrive(token) }
    }

    /** Give up on a request this build cannot read, and tell the desktop so. */
    fun giveUp() {
        postDrive("giveUp") {
            val held = confirm ?: return@postDrive
            if (held.abandon()) flushAfterDecision()
            syncHeld()
        }
    }

    /** Relay the human LOOK at the held address named by [token] and put the sealed answer on the wire. */
    fun acknowledgeVerify(token: Long) {
        postDrive("acknowledgeVerify") {
            val held = verify ?: return@postDrive
            held.acknowledge(token)
            flushAfterDecision()
            syncHeld()
        }
    }

    /** Take down every outcome notice this controller holds: a decision, a verification outcome, a delivery
     * failure. Never a held question or fault. */
    fun dismissNotices() {
        postDrive("dismissNotices") {
            confirm?.clearDecision()
            verify?.clearOutcome()
            deliveryFailed = false
        }
    }

    /** This phone's adapter went off. */
    fun adapterWentOff() {
        postDrive("adapterOff") {
            if (closed.get()) return@postDrive
            val held = confirm?.request != null || verify?.request != null
            if (driver == null && !held && !centralConnected && !linkUp && !advertising) return@postDrive
            centralLeft("adapter off")
            // A radio off here is the person's to fix, and the screen says so: no silence counts against the desktop.
            endStallWatches()
            advertising = false
        }
    }

    /** The central left, by its own disconnect or with this phone's adapter; [why] names which. [awaitReturn]: a
     * session dropped with no goodbye waits for its desktop for a limited time. */
    private fun centralLeft(why: String, awaitReturn: Boolean = false) {
        sessionStall.end()
        centralConnected = false
        linkUp = false
        // A desktop a hint named is this connection's; the next central names itself again.
        pin.release()
        val d = driver
        driver = null
        // An answer whose last frame the stack never reported sent did not reach the desktop.
        if (awaitedFrames != null) settleAnswer(false)
        val lastPhase = d?.let { fence.call(null) { it.phase() } }
        val line = "$why (phase=$lastPhase)"
        if (lastPhase == SapSession.Phase.FAILED && phase != lastPhase) log.fault(line) else log(line)
        // The desktop's normal exit is SESSION_CLOSE and THEN a link drop. If the drop lands inside the tick window
        // the screen would otherwise never learn the session ended, and would sit on "Waiting for AirNox Wallet…" for
        // good.
        if (lastPhase != null && lastPhase.isTerminal()) {
            endStallWatches()
            syncFinished = d?.syncCued == true
            terminal = true
            // Posted, not called: this runs inside the peripheral's own teardown.
            postDrive("stopEnded") { stopEnded() }
        } else if (d != null) {
            // An open session dropped with no goodbye: it stays recoverable, and the wait for the desktop
            // starts again. A link that never opened a session (a refused open) is not a lost one.
            linksLost++
            if (awaitReturn) {
                val opened = lastPhase == SapSession.Phase.OPERATIONAL
                if (opened) armLink(StallPhase.BLE_DROPPED) else restoreWaitBeforeCentral()
            }
        }
        // A held request dies with the link — there is nothing to flush an answer over.
        confirm?.linkLost()
        verify?.linkLost()
        syncHeld()
        // Unlike pairing there is no "keep for SAS confirm" step: a session serving reads has no human
        // decision to wait for, so a dropped link ends it and frees the slot for the next connection.
        if (d != null) {
            // Still the ASYNC form, and still scoped to THIS controller's driver. Blocking here would
            // park the drive thread on the manager's mutex for a teardown nobody is waiting on, and a
            // late-running release must no-op rather than close a successor.
            slot.releaseAsync(d)
        }
    }

    /** The session reached a terminal: what it still owes goes out, then the peripheral stops, so no desktop can
     * connect to an endpoint nothing will serve. */
    private fun stopEnded() {
        endStallWatches()
        peripheral.serviceOutbound()
        peripheral.stop()
        // stop() drops the central without the listener's goodbye, so the facts the workspace reads go with it here.
        advertising = false
        centralConnected = false
        linkUp = false
    }

    /** Leave the held address unanswered and tell the desktop so, with [reason]: the verify screen's own
     * [VerifyExit.reason] (the user cancelled, or its window ran out), or busy from its fault screen. */
    fun giveUpVerify(reason: SapSession.FailReason) {
        postDrive("giveUpVerify") { abandonVerifyOnDrive(reason) }
    }

    /** Queues [block] on the drive thread and says so if it never runs: a human's approval must not vanish without
     * a word. */
    private fun postDrive(what: String, onDropped: () -> Unit = {}, block: () -> Unit) {
        // FENCED, as the pairing controller's: an exception escaping a Handler runnable kills the process, and a
        // driver throws by design once closed. A lock's close is already stood down by [fence]; anything else is said.
        val fenced = {
            try {
                block()
            } catch (t: Throwable) {
                log.fault("\"$what\" failed on the drive thread", t)
                lastError = UiMessage.ofRefusal(t, R.string.session_step_dropped)
            }
        }
        if (device.post(fenced)) return
        onDropped()
        log.fault("the drive thread is gone; \"$what\" was dropped")
        lastError = UiMessage.of(R.string.session_step_dropped)
    }

    /** A decision is not a frame: approving or rejecting seals a response, but the peripheral's frame path runs on
     * inbound writes and notification completions, and a desktop waiting for a human sends neither. */
    private fun flushAfterDecision() {
        // A tap that lands after the link went has nothing to answer over: no flush, and no card for it.
        if (driver == null) return
        val mark = peripheral.serviceOutboundMarked()
        if (mark == null) {
            log.fault("the decision was recorded but nothing left the radio")
            settleAnswer(false)
            return
        }
        awaitedFrames = mark.taken
        onFramesSent(mark)
    }

    /** The stack reported the link's outbound [mark]: an awaited answer is sent at its count, unsent on a failure. */
    private fun onFramesSent(mark: OutboundMark) {
        val awaited = awaitedFrames ?: return
        if (mark.broken) {
            log.fault("the stack reported a frame of the answer failed")
            settleAnswer(false)
        } else if (mark.sentThrough >= awaited) {
            settleAnswer(true)
        }
    }

    /** Settle the flushed answer: the confirm state's decision learns whether it left
     * ([DeviceConfirmState.markDelivered]), and an unsent one raises [deliveryFailed], which no later flush clears
     * (a dismissal, a new link or a teardown does). */
    private fun settleAnswer(sent: Boolean) {
        awaitedFrames = null
        confirm?.markDelivered(sent)
        if (!sent) deliveryFailed = true
    }

    /** Stops advertising, drops any central and releases the session. Idempotent and non-blocking: the teardown is
     * queued on the drive thread, and the next link waits for it. */
    fun close() {
        if (!closed.compareAndSet(false, true)) return
        val handoff = CompletableDeferred<Any?>()
        if (everOpened) slot.releaseAsyncOnHandoff(handoff)
        val queued = device.post { teardownOnDrive(handoff) }
        if (!queued) {
            // Running the teardown inline is only safe once the drive thread is genuinely DEAD: `quitSafely()` makes
            // `post` fail IMMEDIATELY while the thread goes on draining what is already queued, so a failed post is
            // not by itself evidence that nobody else is on the endpoint.
            if (device.awaitDead(DEAD_LOOPER_JOIN_MS)) {
                log("the drive thread is gone; tearing down on the caller's thread")
                teardownOnDrive(handoff)
            } else {
                log.fault("the drive thread neither accepts work nor finishes; the endpoint was NOT torn down")
                handoff.complete(null)
            }
        }
    }

    /** The teardown itself. Drive thread, except on the dead-looper fallback in [close]. */
    private fun teardownOnDrive(handoff: CompletableDeferred<Any?>) {
        try {
            // ONLY while we still hold the driver.
            if (driver != null && !fence.isRetired) {
                val owed = (confirm?.abandon() == true) or (verify?.abandon(SapSession.FailReason.BUSY) == true)
                if (owed) peripheral.serviceOutbound()
                // ...then SAY SO with an authenticated SESSION_CLOSE: Android tells a connected central nothing when
                // a GATT server goes away, so without it a desktop holds a link to a restarted peripheral and every
                // later sync fails here unexplained.
                if (driver?.let { d -> fence.call(false) { d.sealGoodbye() } } == true) peripheral.serviceOutbound()
            }
            confirm = null
            verify = null
            deliveryFailed = false
            advertising = false
            linkUp = false
            runCatching { peripheral.stop() }
        } finally {
            endStallWatches()
            // Whatever was held is over for anyone told about it (a notification), even if the abandon threw.
            watch.endAll(HeldEnd.CLOSED)
            // ALWAYS, even if the abandon or the stop threw: the promise is what a waiting flow joins on,
            // and an unkept one costs the next link its slot for the whole ledger bound.
            val d = driver
            driver = null
            handoff.complete(d)
        }
    }


    private companion object {
        const val TAG = "BleSession"

        /** How long the dead-looper fallback waits for the drive thread to actually finish. */
        const val DEAD_LOOPER_JOIN_MS = 2_000L

        /** How long a LOCK waits for its flush to reach the drive thread and back — see [lockFlush]. Short
         *  on purpose: the work itself is one queue drain and one notification, so anything slower means the
         *  thread is busy with something else, and a lock is the last thing that may queue behind it. */
        const val LOCK_FLUSH_BOUND_MS = 250L
    }
}
