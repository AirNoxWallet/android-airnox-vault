package app.airnox.vault.ui.pairing

import app.airnox.vault.transport.NfcReadiness
import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.airnox.vault.R
import app.airnox.vault.text.LinkRefused
import app.airnox.vault.text.UiMessage
import app.airnox.vault.device.NfcPairingArming
import app.airnox.vault.device.NfcPairingEnd
import app.airnox.vault.device.NfcResponderHolder
import app.airnox.vault.device.GrantChange
import app.airnox.vault.device.PeerDirectory
import app.airnox.vault.device.PeerStallWatch
import app.airnox.vault.device.SapPairingDriver
import app.airnox.vault.device.SapSessionManager
import app.airnox.vault.device.SapDeviceLooper
import app.airnox.vault.device.SapDeviceLooperHolder
import app.airnox.vault.device.SapSessionManagerHolder
import app.airnox.vault.device.SlotRelease
import app.airnox.vault.device.SessionParams
import app.airnox.vault.device.SlotBusy
import app.airnox.vault.device.StallPhase
import app.airnox.vault.device.StaticHex
import app.airnox.vault.transport.HostCardUri
import app.airnox.vault.transport.SapPairingSession
import app.airnox.vault.transport.SapQrCodec
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** The pairing and peers flow's state holder. The PEERS half reads the durable roster through [PeerDirectory];
 * every edit (an ACL grant, a pro consent, a revocation) is a roster WRITE then a re-read, keyed on the peer's
 * full static, never the grindable fingerprint the user reads. */
class PairingController(
    registry: WalletRegistry,
    private val directory: PeerDirectory,
    private val scope: CoroutineScope,
    startStep: PairingStep = PairingStep.Peers,
    private val sessions: SapSessionManager? = null,
    private val appPassword: () -> CharArray? = { null },
    // The application context the BLE peripheral needs (BluetoothManager). Null keeps BLE a preview (e.g. in a
    // unit test): the QR transport pairs for real without it.
    private val appContext: Context? = null,
    // How the manager's slot is freed when nobody can wait for it. Every form is scoped to the OWNED driver, so a
    // stale queued release can never close a successor's occupant, and a flow that never took the slot has nothing to
    // release.
    private val slotRelease: SlotRelease = SapSessionManagerHolder,
    // The thread every BLE endpoint touch runs on (phone health F).
    private val device: SapDeviceLooper? = null,
    // How the live BLE pairing is BUILT once the advertise step has a window, a slot and a context. The drive thread
    // arrives as an ARGUMENT, resolved in [startBleSession] as before, so the choice between an injected thread and
    // the process-scoped one is still made in one place and never in a default expression.
    private val bleController: (
        Context, SapSessionManager, () -> CharArray?, UUID, SapDeviceLooper, SlotRelease,
    ) -> BlePairingController = { ctx, live, password, uuid, drive, slot ->
        BlePairingController(
            ctx, live, password, QR_MAX_MESSAGE_SIZE,
            serviceUuid = uuid,
            device = drive,
            slot = slot,
        )
    },
    // Where the NFC route arms the card for the scanned desktop: the process-scoped responder, a fake in a test.
    private val nfcPairing: NfcPairingArming = NfcResponderHolder,
    // This phone's NFC right now: the flow passes the real probe, a test its own.
    private val nfcReadiness: () -> NfcReadiness = { NfcReadiness.ON },
    // The clock and the main-thread timer the pairing steps' peer-silence watches read: the real ones, a test's own.
    private val nowMs: () -> Long = { SystemClock.elapsedRealtime() },
    private val stallSchedule: (Long, () -> Unit) -> () -> Unit = { ms, block ->
        val job = scope.launch { delay(ms); block() }
        ({ job.cancel() })
    },
) {
    val wallets: List<WalletSummary> = registry.wallets()

    /** What the peers screen knows about the roster. */
    sealed interface PeersState {
        /** Not read yet. */
        data object Loading : PeersState

        /** The roster could not be read — locked, or a KEK this device can no longer use. */
        data class Unavailable(val reason: UiMessage) : PeersState

        /** What the roster holds, as of the last read. */
        data class Loaded(val peers: List<Peer>) : PeersState
    }

    var peersState by mutableStateOf<PeersState>(PeersState.Loading)
        private set

    /** The peers currently known, or empty while loading/unavailable — for callers that only render a list.
     *  A screen that must distinguish "none" from "cannot read" reads [peersState]. */
    val peers: List<Peer> get() = (peersState as? PeersState.Loaded)?.peers ?: emptyList()

    /** Set while a roster operation is in flight, so a screen can disable the controls that start one
     *  rather than letting a second tap race the first. */
    var busy by mutableStateOf(false)
        private set

    /** The last write failure, for a screen to surface. Cleared when the next operation starts — a stale
     *  error is its own kind of lie. */
    var lastError by mutableStateOf<UiMessage?>(null)
        private set

    /** What the last landed grant edit will do, for the record screen to say (a tick shares the wallet with that
     *  desktop at its next connection, an untick takes it off). Set only AFTER the write returned true, and
     *  cleared when the next operation starts, like [lastError]. */
    var lastNotice by mutableStateOf<UiMessage?>(null)
        private set

    var current by mutableStateOf(startStep)
        private set

    private val backStack = mutableStateListOf<PairingStep>()
    val canGoBack: Boolean get() = backStack.isNotEmpty()

    var transport by mutableStateOf(PairingTransport.BLE)
        private set
    var sas by mutableStateOf("")
        private set
    var pendingPeerName by mutableStateOf("")
        private set

    /** The live QR pairing, while one runs (the QR step + the compare step). Null in the preview. */
    var qr by mutableStateOf<QrPairingController?>(null)
        private set

    /** The manager-granted driver behind [qr] — the ownership token the scoped slot release takes. The
     *  BLE sibling lives inside [BlePairingController] (opened on connect) and is read off [ble]. */
    private var qrDriver: SapPairingDriver? = null

    /** The live BLE pairing, while one runs (the advertise step + the compare step). Null in the preview. */
    var ble by mutableStateOf<BlePairingController?>(null)
        private set

    /** The derived rendezvous UUID the next BLE pairing advertises under, armed by a scanned card. Null means
     * there is nothing to advertise: there is no fixed UUID to fall back to. */
    var pendingBleServiceUuid: UUID? = null
        private set

    /** The card the armed BLE window came from, bound into the pairing opened under it; dropped with the window. */
    private var pendingBleCard: HostCardUri.HostCard? = null

    /** Whether the NFC route armed the card for its desktop; disarmed on every way out of [PairingStep.NfcTap]. */
    private var nfcArmed = false

    /** The tap step's wait for the reader ([StallPhase.NFC_TAP]); the reader's traffic restarts it. Main thread. */
    private var nfcStall: PeerStallWatch? = null

    /** The name this phone holds for the desktop the NFC route pairs again, or null when that desktop is new here. */
    var nfcRepairName by mutableStateOf<String?>(null)
        private set

    /** This phone's NFC as the tap step last read it: none arms nothing, off arms the card and offers the settings. */
    var nfcState by mutableStateOf(NfcReadiness.ON)
        private set

    /** The wallets the user has ticked on the grant screen, before it is written. */
    val grantSelection = mutableStateListOf<String>()

    /** The desktop the grant step is about: the verified static the pairing pinned, all 32 bytes and never the
     * fingerprint. */
    val grantTarget: ByteArray?
        get() = (current as? PairingStep.Grant)?.let { StaticHex.decode(it.staticHex) }


    fun goTo(step: PairingStep) {
        backStack.add(current)
        current = step
    }

    /** Back to the peers list — what tapping the already-lit Devices tab means. REFUSED while this flow owns the
     * link. */
    fun popToRoot() {
        if (current.ownsTheLink()) return
        backStack.clear()
        current = PairingStep.Peers
    }

    fun back() {
        // A confirm under way has spent the endpoint and is recording the peer: leaving now would close the driver
        // under it, losing the journal entry and the grant step.
        if (busy && current == PairingStep.SasCompare) return
        // Leaving a live-pairing step abandons the pairing: an endpoint the user navigated away from must not be able
        // to complete later.
        val leavingCompare = current == PairingStep.SasCompare
        if (current == PairingStep.QrPairing || current == PairingStep.SasCompare) endQr()
        if (current == PairingStep.BleAdvertise) {
            endBle()
            dropBleWindow()
        }
        if (current == PairingStep.NfcTap) endNfc()
        if (backStack.isNotEmpty()) current = backStack.removeAt(backStack.lastIndex)
        // The QR step under the compare step has no turn machine left to show, so the pop goes on to the step the
        // pairing started from, where the QR step's own cancel lands.
        if (leavingCompare && current == PairingStep.QrPairing && backStack.isNotEmpty()) {
            current = backStack.removeAt(backStack.lastIndex)
        }
    }

    /** The card window's shape belongs to the arrival that armed it: leaving the advertise step for the roster
     * drops it, so nothing can advertise a stale window later. */
    private fun dropBleWindow() {
        pendingBleServiceUuid = null
        pendingBleCard = null
    }

    private fun jump(step: PairingStep) {
        backStack.clear()
        current = step
    }

    /** Reloads the roster and opens the QR pairing as one serialized unit. Two separate calls would not do: the
     * second would be refused while [busy] is set, and nothing would say so. */
    fun refreshThenStartQrPairing(card: HostCardUri.HostCard? = null) = serialize {
        reload()
        transport = PairingTransport.QR
        val slot = sessions
        if (slot == null) {
            lastError = NO_LINK_SLOT // A build with no link slot can open nothing.
        } else {
            openQrPairing(slot, card)
        }
    }

    /** Lands on the advertise step with the derived rendezvous UUID armed for the peripheral. Armed before the
     * roster is reloaded, because a pairing needs no roster. */
    fun refreshThenStartBlePairing(serviceUuidText: String, card: HostCardUri.HostCard? = null) = serialize {
        transport = PairingTransport.BLE
        pendingBleServiceUuid = UUID.fromString(serviceUuidText)
        pendingBleCard = card
        goTo(PairingStep.BleAdvertise)
        reload()
    }

    /** The NFC route (an NFC card, from a desktop new here or one paired again): arm the NFC card for that desktop
     * and wait on the tap step. The pairing its OPEN starts is bound to [card] and confirmed on the drive thread
     * under the default name; its outcome lands here ([onNfcOutcome]). */
    fun refreshThenStartNfcPairing(card: HostCardUri.HostCard) = serialize {
        transport = PairingTransport.NFC
        nfcRepairName = null
        nfcState = nfcReadiness()
        // With NFC off the card is armed all the same: it answers the tap the moment NFC is on.
        if (nfcState != NfcReadiness.ABSENT) {
            nfcArmed = true
            nfcPairing.arm(card, onTraffic = { scope.launch { nfcStall?.progress() } }) { end ->
                scope.launch { onNfcEnd(end) }
            }
            endNfcStall()
            countNfcWait()
        }
        goTo(PairingStep.NfcTap)
        reload()
        nfcRepairName = peers.firstOrNull { it.staticPub.contentEquals(card.staticPub) }?.name
    }

    /** NFC may have moved (a switch, or a return to the screen): read again while the tap step is on screen. */
    fun nfcRechecked() {
        if (current != PairingStep.NfcTap) return
        nfcState = nfcReadiness()
        countNfcWait()
    }

    /** The tap step's wait for a reader ([StallPhase.NFC_TAP]) counts only while the card is armed and NFC is on:
     * with NFC off no reader can answer, and the screen asks the person to turn it on. */
    private fun countNfcWait() {
        if (!nfcArmed || nfcState != NfcReadiness.ON) return endNfcStall()
        if (nfcStall != null) return
        nfcStall = PeerStallWatch(nowMs, stallSchedule, ::standDown).also { it.arm(StallPhase.NFC_TAP) }
    }

    /** The NFC pairing ended on the drive thread. After the user left the step only a pairing whose confirm began
     * first is said, since the desktop it recorded shows on the list; a fault is reported. */
    private suspend fun onNfcEnd(end: NfcPairingEnd) {
        while (busy) delay(NFC_OUTCOME_WAIT_MS)
        endNfcStall()
        if (current != PairingStep.NfcTap) {
            if (end is NfcPairingEnd.Outcome && end.outcome is SapPairingDriver.Outcome.Paired) {
                reloadQuietly()
                lastNotice = UiMessage.of(R.string.pairing_nfc_paired_hint)
            }
            return
        }
        nfcArmed = false
        when (end) {
            is NfcPairingEnd.Outcome -> serialize { applyPairOutcome(end.outcome, DEFAULT_PEER_NAME, end.pinned) {} }
            is NfcPairingEnd.Fault -> {
                val e = end.error
                toPeers()
                lastError = UiMessage.ofRefusal(e, R.string.pairing_failed_with, e::class.simpleName ?: "unknown")
            }
        }
    }

    /** Open the REAL pairing over the animated-QR link and go to the QR step. Refusals are reported on the current
     * screen: the app is locked (no password to open the identity), the link slot is busy, or the identity is not
     * bootstrapped (the driver throws). */
    private suspend fun openQrPairing(slot: SapSessionManager, card: HostCardUri.HostCard? = null) {
        val pw = appPassword() ?: throw LinkRefused(UiMessage.of(R.string.pairing_app_locked))
        // A previous screen's slot release is asynchronous; wait it out before taking the slot, so a user who just
        // closed a link is not refused as busy.
        slotRelease.awaitPendingRelease()
        val driver = slot.startPairing(
            pw, SapPairingSession.Transport.QR, SapQrCodec.maxFramePayload(QR_ECC), QR_MAX_MESSAGE_SIZE, card,
        ) ?: throw LinkRefused(SlotBusy.line(slot))
        val link = QrPairingController(
            driver, driver.qrLink(), QR_ECC, nowMs = nowMs, onStalled = { standDown(StallPhase.QR_PAIRING) },
            fence = driver.fence,
        )
        try {
            link.start()
        } catch (t: Throwable) {
            slot.release(driver) // scoped: frees the slot only while OUR fresh pairing still holds it
            throw t
        }
        qrDriver = driver
        qr = link
        goTo(PairingStep.QrPairing)
    }

    /** Create the BLE pairing controller. */
    fun startBleSession() {
        if (ble != null) return
        // The window comes first: with no UUID armed there is nothing this step can advertise, so it refuses and says
        // so. The card is part of the window, because the desktop binds a BLE pairing to the card it shows.
        val armed = pendingBleServiceUuid
        val card = pendingBleCard
        if (armed == null || card == null) {
            lastError = NO_CARD_WINDOW
            return
        }
        val live = sessions ?: return
        val ctx = appContext ?: return
        // The controller owns the peripheral and opens the pairing session ON CONNECT, sized to the negotiated
        // MTU (the identity check runs there too). Construction is synchronous — no driver is opened yet.
        ble = bleController(ctx, live, appPassword, armed, device ?: SapDeviceLooperHolder.looper, slotRelease)
            .also { it.card = card }
    }

    /** This phone's Bluetooth went off under the advertise step. */
    fun onBluetoothOff() {
        endBle()
    }

    /** The BLE handshake reached its code. The scanned card stands for the comparison: a pairing the card does not
     * bind is rejected, so a code nobody compares never records a peer. */
    fun onBleSasReady() {
        val live = ble ?: return
        val code = live.sas ?: return
        sas = code
        pendingPeerName = DEFAULT_PEER_NAME
        if (live.cardBound) confirmSas(DEFAULT_PEER_NAME) else rejectSas()
    }

    /** The advertise step stops being findable by itself: the app left the screen ([BleWindowEnd.AWAY]), or no
     * desktop connected within [BLE_WINDOW_MS] ([BleWindowEnd.TIMED_OUT]). */
    fun standDownBle(why: BleWindowEnd) {
        if (current != PairingStep.BleAdvertise) return
        if (ble?.sas != null) return
        endBle()
        dropBleWindow()
        lastError = when (why) {
            BleWindowEnd.AWAY -> BLE_STOPPED_AWAY
            BleWindowEnd.TIMED_OUT -> BLE_STOPPED_TIMED_OUT
        }
    }

    /** A pairing step the desktop stopped driving stands down by itself: the QR turns with no message consumed for
     * [StallPhase.QR_PAIRING] end as Cancel ends them, and the NFC tap step with no reader for
     * [StallPhase.NFC_TAP] disarms the card and stays. */
    internal fun standDown(phase: StallPhase) {
        when {
            phase == StallPhase.QR_PAIRING && current == PairingStep.QrPairing -> {
                cancelPairing()
                lastError = QR_STOPPED_TIMED_OUT
            }
            phase == StallPhase.NFC_TAP && current == PairingStep.NfcTap -> {
                endNfc()
                lastError = NFC_STOPPED_TIMED_OUT
            }
        }
    }

    /** The QR turn machine reached the SAS (PAIR_CONFIRM in): read it off the handshake and go compare. */
    fun onQrSasReady() {
        val live = qr ?: return
        val code = live.sas() ?: return // closed since the tick that reached it: the screen has stood down
        sas = code
        pendingPeerName = DEFAULT_PEER_NAME
        goTo(PairingStep.SasCompare)
    }

    /** Abandon the live QR pairing (the user cancelled the QR step). Pops to the step before it. */
    fun cancelPairing() {
        endQr()
        back()
    }

    /** The user confirmed that the code matches: finish the handshake and durably record the peer under
     * [peerName], with no rights. Sharing a wallet is a separate choice. */
    fun confirmSas(peerName: String = pendingPeerName) {
        val name = peerName.trim().ifEmpty { DEFAULT_PEER_NAME }
        val bleC = ble
        val qrC = qr
        when {
            bleC != null -> serialize {
                val outcome = bleC.confirm(name)
                applyPairOutcome(outcome, name, bleC.pinnedPeerStatic) { endBleAwait() }
            }
            qrC != null -> serialize {
                val outcome = qrC.confirm(name)
                applyPairOutcome(outcome, name, qrC.pinnedPeerStatic()) { endQrAwait() }
            }
            // SHOULD BE UNREACHABLE: a confirm comes from the QR compare step or from onBleSasReady, each of which
            // requires its own live driver.
            else -> {
                lastError = NOTHING_TO_CONFIRM
                toPeers()
            }
        }
    }

    /** Try the record of a confirmed pairing once more, after its confirm threw with the endpoint spent (the live
     * transport's `recordPending`); the outcome is applied as a confirm's, and a throw is said with the offer
     * kept. */
    fun retrySave(peerName: String = pendingPeerName) {
        val name = peerName.trim().ifEmpty { DEFAULT_PEER_NAME }
        val bleC = ble
        val qrC = qr
        when {
            bleC != null -> serialize {
                val outcome = bleC.retrySave(name)
                // Read before the teardown below, which drops the link either way.
                val stayed = bleC.centralConnected
                applyPairOutcome(outcome, name, bleC.pinnedPeerStatic) { endBleAwait() }
                retryLine(outcome, desktopConnected = stayed)?.let { if (lastError == null) lastError = it }
            }
            qrC != null -> serialize {
                val outcome = qrC.retrySave(name)
                applyPairOutcome(outcome, name, qrC.pinnedPeerStatic()) { endQrAwait() }
                retryLine(outcome, desktopConnected = true)?.let { if (lastError == null) lastError = it }
            }
        }
    }

    /** Apply a confirm outcome uniformly across transports. What follows a grant is a SESSION, and the manager
     * admits exactly one live thing at a time: a pairing still occupying the slot makes that session's `open()`
     * return null (BUSY, refused and never queued). */
    private suspend fun applyPairOutcome(
        outcome: SapPairingDriver.Outcome,
        name: String,
        pinned: ByteArray?,
        end: suspend () -> Unit,
    ) {
        when (outcome) {
            is SapPairingDriver.Outcome.Paired -> {
                pendingPeerName = name
                grantSelection.clear()
                replaceAnswered = false
                reload() // the roster is the authority: the new row is on screen before the user returns
                end()
                if (pinned == null) {
                    // SHOULD BE UNREACHABLE: the endpoint hands the static over exactly when it reports PAIRED, which
                    // is what Outcome.Paired means.
                    lastError = UiMessage.of(R.string.pairing_identity_unreadable)
                    jump(PairingStep.Success)
                } else {
                    jump(PairingStep.Grant(StaticHex.encode(pinned)))
                }
            }
            SapPairingDriver.Outcome.NotAtCompareStep -> {} // a stray / duplicate tap: nothing happened
            else -> {
                lastError = describe(outcome)
                end()
                toPeers()
            }
        }
    }

    /** The user reported the codes DIFFERED. */
    fun rejectSas() {
        val bleC = ble
        val qrC = qr
        when {
            // The rejection is sent on the drive thread before this returns. It is not serialized: that refuses
            // re-entry while busy, and the control that aborts a suspected interception must never ignore a tap.
            bleC != null -> scope.launch {
                val outcome = runCatching { bleC.reject() }.getOrElse {
                    if (it is CancellationException) throw it
                    lastError = UiMessage.ofRefusal(it, R.string.pairing_rejection_not_relayed)
                    SapPairingDriver.Outcome.NotAtCompareStep
                }
                if (outcome != SapPairingDriver.Outcome.NotAtCompareStep) lastError = describe(outcome)
                endBle()
                toPeers()
            }
            qrC != null -> {
                val outcome = qrC.reject()
                if (outcome != SapPairingDriver.Outcome.NotAtCompareStep) lastError = describe(outcome)
                endQr()
                toPeers()
            }
            else -> toPeers()
        }
    }

    private fun describe(outcome: SapPairingDriver.Outcome): UiMessage = when (outcome) {
        is SapPairingDriver.Outcome.Paired -> UiMessage.of(R.string.pairing_outcome_paired)
        SapPairingDriver.Outcome.RejectedByUser -> UiMessage.of(R.string.pairing_outcome_rejected)
        SapPairingDriver.Outcome.MitmDetected -> UiMessage.of(R.string.pairing_outcome_mitm)
        SapPairingDriver.Outcome.Malformed -> UiMessage.of(R.string.pairing_outcome_malformed)
        SapPairingDriver.Outcome.CardMismatch -> UiMessage.of(R.string.pairing_outcome_card)
        SapPairingDriver.Outcome.NotAtCompareStep -> UiMessage.of(R.string.pairing_outcome_nothing_to_confirm)
        SapPairingDriver.Outcome.NotConfirmed -> UiMessage.of(R.string.pairing_outcome_not_completed)
    }

    /** Release a live QR pairing: detach the link, close the endpoint, free the shared slot. */
    private fun endQr() {
        val live = qr ?: return
        val owned = qrDriver
        qr = null
        qrDriver = null
        runCatching { live.close() }
        owned?.let { slotRelease.releaseAsync(it) }
    }

    /** Release a live BLE pairing: stop advertising, drop the central, tear the endpoint down and free the slot. */
    private fun endBle() {
        val live = ble ?: return
        ble = null
        live.close()
    }

    /** The AWAITED forms, for a caller that must know the single slot is actually free before it acts — which a
     * continuation into a SESSION must, since the manager refuses a second occupant rather than queueing it.
     * [endQr] / [endBle] stay fire-and-forget for the paths that only need the endpoint gone. */
    private suspend fun endQrAwait() {
        val live = qr
        val owned = qrDriver
        qr = null
        qrDriver = null
        if (live != null) runCatching { live.close() }
        awaitSlotFree(owned)
    }

    private suspend fun endBleAwait() {
        val live = ble ?: return
        ble = null
        // close() has ALREADY put the release in the ledger, so this wait is only about ORDERING — the
        // continuation must not offer the next link before the slot is actually free. Being cancelled here
        // therefore costs the continuation its head start and nothing else; it cannot strand the slot.
        val handoff = live.close()
        withTimeoutOrNull(SLOT_HANDOFF_WAIT_MS) { handoff.await() }
        if (!handoff.isCompleted) return // the ledger carries it; the open's own named refusal explains it
        awaitSlotFree(handoff.await())
    }

    /** Waits until the slot is free of [owned], the driver this flow was granted. A cancellation is rethrown,
     * never swallowed. */
    private suspend fun awaitSlotFree(owned: Any?) {
        val slot = sessions ?: return
        if (owned == null) return
        try {
            slot.release(owned)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            lastError = UiMessage.ofRefusal(e, R.string.pairing_failed_with, e::class.simpleName ?: "unknown")
        }
    }

    /** Release whatever this flow still holds — for a screen going away. The BLE one CANNOT be — it may only be
     * touched on the drive thread — so its teardown is queued and its slot release enters the ledger from inside
     * `close()`, which is what keeps the endpoint's life bounded by something other than this screen. */
    fun releaseOnDispose() {
        endNfc()
        val liveQr = qr
        val liveBle = ble
        val ownedQr = qrDriver
        qr = null
        ble = null
        qrDriver = null
        if (liveQr != null) runCatching { liveQr.close() }
        // BLE's occupant is the drive thread's to name; close() registers its own scoped release.
        if (liveBle != null) liveBle.close()
        // Scoped to what this wizard actually held. A wizard that never took the slot (the preview, or a
        // BLE advertise nobody connected to) releases NOTHING — the unscoped form here could close an
        // occupant some other flow had legitimately taken by the time this queued release ran.
        ownedQr?.let { slotRelease.releaseAsync(it) }
    }

    // ── The grant that follows a pairing ────────────────────────────────────────────────────────────────

    /** Toggle one wallet in the pending grant. Local only — nothing is written until [commitGrant]. */
    fun toggleGrant(walletId: String) {
        if (!grantSelection.remove(walletId)) grantSelection.add(walletId)
    }

    /** Write the grant for the desktop just paired, then hand the flow on via [onGranted] so the host can run the
     * bootstrap sync for THAT static. Not called when no ticked wallet is left to sync. A ticked wallet that is gone,
     * or being deleted, at the write is not shared, and the person is told. */
    fun commitGrant(onGranted: (ByteArray) -> Unit) {
        val target = grantTarget ?: return
        serialize {
            requireIdleSlot()
            val wanted = grantSelection.toSet()
            val unticked = wallets.map { it.id }.toSet() - wanted
            val granted = directory.changeGrant(target, GrantChange(share = wanted, unshare = unticked))
            reload() // the roster is the authority, and it must be settled BEFORE the host takes over
            if (granted == null) {
                lastError = UiMessage.of(R.string.pairing_desktop_already_removed)
                return@serialize
            }
            if (wanted.isEmpty()) return@serialize
            if (granted.none { it in wanted }) {
                // Every ticked wallet was deleted while the choice was open: a sync would have nothing to return.
                lastError = UiMessage.of(R.string.pairing_wallet_already_removed)
                return@serialize
            }
            if (!granted.containsAll(wanted)) {
                toPeers()
                lastError = UiMessage.of(R.string.pairing_wallet_already_removed)
                return@serialize
            }
            // LAST, deliberately: the callback hands the flow to the host, which swaps this screen out. Any
            // work left after it would run against a composition on its way down.
            onGranted(target)
        }
    }

    /** Leave the grant screen without sharing anything. The peer stays paired, DEFAULT DENY. */
    fun skipGrant() {
        grantSelection.clear()
        toPeers()
    }

    // ── Whether the desktop just paired replaces one paired before ───────────────────────────────────────

    /** Set once the Grant step's replace question is answered (an unpair that landed, or [keepAll]); a new pairing's
     *  Grant step asks again. Main thread. */
    private var replaceAnswered by mutableStateOf(false)

    /** The desktops the Grant step offers to unpair as replaced by the one just paired: every roster record but
     * [grantTarget], compared on the full static. */
    val replaceCandidates: List<Peer>
        get() {
            val target = grantTarget ?: return emptyList()
            if (replaceAnswered) return emptyList()
            return peers.filterNot { it.staticPub.contentEquals(target) }
        }

    /** Unpairs [peer], replaced by the desktop just paired, through the same path as [forget]. A refusal keeps the
     * question open and is shown. */
    fun replaceWith(peer: Peer) {
        if (busy) return
        if (replaceCandidates.none { it.staticPub.contentEquals(peer.staticPub) }) {
            // A confirm on a desktop a quiet reload dropped meanwhile: said as the forget path says it.
            val open = grantTarget != null && !replaceAnswered
            if (open && peers.none { it.staticPub.contentEquals(peer.staticPub) }) {
                lastError = UiMessage.of(R.string.pairing_desktop_already_removed)
            }
            return
        }
        replaceAnswered = true
        serialize {
            var removed = false
            try {
                removed = forgetEndingItsLink(peer.staticPub)
                reload()
            } finally {
                if (!removed) replaceAnswered = false
            }
            if (removed) {
                lastNotice = UiMessage.of(R.string.pairing_replace_unpaired, peer.name.ifBlank { peer.id })
            } else {
                lastError = UiMessage.of(R.string.pairing_desktop_already_removed)
            }
        }
    }

    /** Answer the replace question with "Keep all": nothing is removed and the question goes. Ignored while [busy]. */
    fun keepAll() {
        if (busy || grantTarget == null) return
        replaceAnswered = true
    }


    fun peerById(id: String): Peer? = peers.firstOrNull { it.id == id }

    /** Re-read the roster. Every write ends with one, so what is on screen is what is on disk. */
    fun refresh() = serialize { reload() }

    /** Re-read the roster after a write made ELSEWHERE (a sync stamping a desktop's last-seen time, a desktop
     * naming itself or asking to be forgotten), quietly: outside [serialize], so it clears no line the user is
     * reading, takes no [busy] and is never dropped for one. */
    fun reloadQuietly() {
        scope.launch {
            try {
                reload()
                clearSyncHintOnceSynced()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // Kept as it is: see above.
            }
        }
    }

    /** Grants or revokes one wallet for [peer], durably: revoked when [peer], as the screen shows it, has it ticked. The
     * write names that wallet alone, so the rest of the grant stays as the roster has it now. A wallet deleted while the
     * screen was open is not shared, and the screen says so. */
    fun toggleBinding(peer: Peer, walletId: String) = write {
        val sharing = walletId !in peer.boundWallets
        val change = if (sharing) GrantChange(share = setOf(walletId)) else GrantChange(unshare = setOf(walletId))
        val granted = directory.changeGrant(peer.staticPub, change)
        if (granted == null) {
            lastError = UiMessage.of(R.string.pairing_desktop_already_removed)
            return@write
        }
        if (sharing && walletId !in granted) {
            lastError = UiMessage.of(R.string.pairing_wallet_already_removed)
            return@write
        }
        // Said only once the roster took the write: a line that promised a share the disk never recorded would be the
        // same lie a stale checkbox is. Named by the wallet's and the desktop's own names, as the rows show them.
        val walletName = wallets.firstOrNull { it.id == walletId }?.name ?: walletId
        val desktopName = peer.name.ifBlank { peer.id }
        lastNotice = UiMessage.of(
            if (sharing) R.string.pairing_grant_will_share else R.string.pairing_grant_will_remove,
            walletName,
            desktopName,
        )
    }

    /** Set the pro-tier consent for [peer], durably, leaving its wallet ACL untouched. */
    fun setProAllowed(peer: Peer, allowed: Boolean) = write {
        if (!directory.setProAllowed(peer.staticPub, allowed)) {
            lastError = UiMessage.of(R.string.pairing_desktop_already_removed)
        }
    }

    /** FORGET a desktop — the user-initiated revocation, keyed on its static. A pairing or another desktop's
     * session on the slot still REFUSES it, as every other roster write is refused. */
    fun forget(peer: Peer) = serialize {
        val removed = forgetEndingItsLink(peer.staticPub)
        // Re-read BEFORE navigating: the peers list must already be the roster's when the user lands on it.
        // Leaving first would show the forgotten desktop for as long as the read takes — and if the read
        // throws, it would leave that stale row on screen with the error reported on a screen the user left.
        reload()
        // Already gone — unpaired from elsewhere while this screen was open. Say so rather than reporting a
        // revocation that did not happen.
        if (!removed) lastError = UiMessage.of(R.string.pairing_desktop_already_removed)
        toPeers()
    }

    private suspend fun forgetEndingItsLink(static: ByteArray): Boolean {
        val slot = sessions ?: return directory.forgetPeer(static)
        // A release still in flight is a link CLOSING, not open: let it land before the slot is judged.
        slotRelease.awaitPendingRelease()
        return slot.endAndThen(static) { directory.forgetPeer(static) }
            ?: throw LinkRefused(UiMessage.of(R.string.pairing_link_open_no_roster_edit))
    }

    private fun write(block: suspend () -> Unit) = serialize {
        requireIdleSlot()
        block()
        reload() // the roster is the authority; never leave the screen showing an unwritten edit
    }

    /** Refuse a roster WRITE while the single link slot is occupied — [PeerDirectory]'s caller obligation,
     * enforced here rather than left as prose. */
    private suspend fun requireIdleSlot() {
        val slot = sessions ?: return
        // A slot whose release is still in flight is closing, not open: wait for it, for a bounded time, before
        // refusing a roster edit.
        slotRelease.awaitPendingRelease()
        if (!slot.isIdle()) {
            throw LinkRefused(UiMessage.of(R.string.pairing_link_open_no_roster_edit))
        }
    }

    /** Runs one roster operation at a time and never lets a failure escape into the composition. */
    private fun serialize(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        lastError = null
        lastNotice = null
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e // never report a cancellation as a failure
            } catch (e: Throwable) {
                lastError = UiMessage.ofRefusal(e, R.string.pairing_failed_with, e::class.simpleName ?: "unknown")
                if (peersState is PeersState.Loading) {
                    peersState = PeersState.Unavailable(lastError!!)
                }
            } finally {
                busy = false
            }
        }
    }

    // The newest read STARTED is the newest roster (the directory serializes them), so an older one finishing late
    // is dropped instead of reverting the list; a newer one that failed does not block an older one that read.
    private var readsStarted = 0L
    private var readLanded = 0L

    private suspend fun reload() {
        val seq = ++readsStarted
        val loaded = directory.pairedPeers().map(::uiPeer)
        if (seq > readLanded) {
            readLanded = seq
            peersState = PeersState.Loaded(loaded)
        }
    }


    fun toPeers() {
        endQr()
        endBle()
        endNfc()
        dropBleWindow()
        jump(PairingStep.Peers)
    }

    /** The NFC hint on the roster, the desktop it is for, and that desktop's last-seen stamp when it was given. */
    private class SyncHint(val message: UiMessage, val static: ByteArray, val lastSeen: Long?)

    private var syncHint: SyncHint? = null

    /** Write the grant after an NFC pairing and return to the roster, saying how the sync is started from here;
     * the line goes once a sync with that desktop lands ([clearSyncHintOnceSynced]). */
    fun commitNfcGrant() = commitGrant { target ->
        toPeers()
        val hint = UiMessage.of(R.string.pairing_nfc_paired_hint)
        lastNotice = hint
        syncHint = SyncHint(hint, target, lastSeenOf(target))
    }

    private fun lastSeenOf(static: ByteArray): Long? = peers.firstOrNull { it.staticPub.contentEquals(static) }?.lastSeen

    /** A quiet re-read that finds the hinted desktop seen again (a sync stamped it) takes the hint down. */
    private fun clearSyncHintOnceSynced() {
        val hint = syncHint ?: return
        if (lastNotice !== hint.message) {
            syncHint = null
            return
        }
        val seen = lastSeenOf(hint.static) ?: return
        if (seen == hint.lastSeen) return
        syncHint = null
        lastNotice = null
    }

    private fun endNfcStall() {
        nfcStall?.end()
        nfcStall = null
    }

    /** Stop answering the scanned desktop's OPEN with a pairing. */
    private fun endNfc() {
        endNfcStall()
        if (!nfcArmed) return
        nfcArmed = false
        nfcPairing.disarm()
    }

    companion object {
        /** What a retried save says beyond its outcome: that there was nothing to save, or that the desktop had
         * left the link and Devices is worth a look. Null otherwise. */
        internal fun retryLine(outcome: SapPairingDriver.Outcome, desktopConnected: Boolean): UiMessage? = when {
            outcome == SapPairingDriver.Outcome.NotAtCompareStep ->
                UiMessage.of(R.string.pairing_outcome_nothing_to_confirm)
            outcome is SapPairingDriver.Outcome.Paired && !desktopConnected ->
                UiMessage.of(R.string.pairing_retry_saved_desktop_left)
            else -> null
        }

        // The link parameters and the default peer name live in [SessionParams] — the pairing and the session
        // that follows it MUST run at the same ECC level and the same message cap, so there is one copy.
        val QR_ECC: SapQrCodec.Ecc get() = SessionParams.QR_ECC
        const val QR_MAX_MESSAGE_SIZE: Int = SessionParams.MAX_MESSAGE_SIZE
        const val DEFAULT_PEER_NAME: String = SessionParams.DEFAULT_PEER_NAME

        /** The refusal an arrival reports in a build that has no link slot to open a pairing on. */
        val NO_LINK_SLOT: UiMessage = UiMessage.of(R.string.pairing_no_link_slot)

        /** A confirm that arrived with no live handshake behind it — there is nothing it could record. */
        val NOTHING_TO_CONFIRM: UiMessage = UiMessage.of(R.string.pairing_nothing_to_confirm)

        /** The advertise step's refusal when no card window armed it — the one message for "there is nothing
         *  to advertise", and the way forward. */
        val NO_CARD_WINDOW: UiMessage = UiMessage.of(R.string.pairing_no_card_window)

        /** How long the BLE advertise step stays findable with no desktop connected ([standDownBle]). */
        const val BLE_WINDOW_MS: Long = 120_000L

        /** What the advertise step says once it stood down by itself ([standDownBle]). */
        val BLE_STOPPED_AWAY: UiMessage = UiMessage.of(R.string.pairing_ble_stopped_away)
        val BLE_STOPPED_TIMED_OUT: UiMessage = UiMessage.of(R.string.pairing_ble_stopped_timeout)

        /** What the QR and NFC pairing steps say once the desktop stopped driving them ([standDown]). */
        val QR_STOPPED_TIMED_OUT: UiMessage = UiMessage.of(R.string.pairing_qr_stopped_timeout)
        val NFC_STOPPED_TIMED_OUT: UiMessage = UiMessage.of(R.string.pairing_nfc_stopped_timeout)

        /** How long a continuation waits for the BLE drive thread to name the occupant it is giving up.
         *  A LIVENESS bound, matching every other wait around this slot: past it the release is handed to
         *  the ledger instead, so it lands late rather than not at all. */
        const val SLOT_HANDOFF_WAIT_MS: Long = 3_000L

        /** How often an NFC outcome checks whether the roster work before it has finished. */
        const val NFC_OUTCOME_WAIT_MS: Long = 50L
    }
}

/** Why the BLE advertise step stood down by itself ([PairingController.standDownBle]). */
enum class BleWindowEnd { AWAY, TIMED_OUT }
