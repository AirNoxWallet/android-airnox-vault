package app.airnox.vault.ui.pairing

import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.airnox.vault.transport.nfcReadiness
import app.airnox.vault.transport.nfcReadinessUpdates
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import app.airnox.vault.device.DeviceCoordinatorHolder
import app.airnox.vault.device.SapSessionManagerHolder
import app.airnox.vault.transport.HostCardUri
import app.airnox.vault.ui.session.LinkEndRequest
import app.airnox.vault.ui.shell.DeviceStatusHolder
import app.airnox.vault.wallet.VaultSession

/** Hosts the pairing + peers flow. */
@Composable
fun PairingFlow(
    onSyncNow: (transport: PairingTransport, staticHex: String) -> Unit = { _, _ -> },
    // Skips the transport choice and opens the QR pairing at once. One shot: the host clears its flag through
    // [onAutoStartConsumed], so a rotation or a relock cannot re-arm a pairing the user cancelled.
    autoStartQr: Boolean = false,
    // The same over BLE: lands on the advertise step with the derived [bleServiceUuidText] armed.
    autoStartBle: Boolean = false,
    bleServiceUuidText: String? = null,
    // The NFC sibling: an NFC card from a desktop this phone is not paired with lands on the tap step, the card armed
    // for that desktop. [card] is the scanned host card every route binds its pairing to (null: none was scanned).
    autoStartNfc: Boolean = false,
    card: HostCardUri.HostCard? = null,
    onAutoStartConsumed: () -> Unit = {},
    // WHETHER A PAIRING IS HOLDING THE DEVICE'S LINK, reported per step ([PairingStep.ownsTheLink]).
    onLinkOpen: (Boolean) -> Unit = {},
    // Whether the NFC tap step waits for its card: the card stays armed for it, the card-free BLE responder does not,
    // or a paired desktop's sync takes the slot the pairing is about to need.
    onNfcCardWaits: (Boolean) -> Unit = {},
    // Whether the wallet choice after a pairing ("Share wallets") is up: the NFC card answers "no wallet is chosen yet"
    // while it is, so a desktop that syncs meanwhile waits instead of failing.
    onWalletChoice: (Boolean) -> Unit = {},
    // Bumped by the host when the user taps the Devices tab this flow is already on. The controller
    // refuses it while a pairing owns the link, so a thumb on the lit tab cannot abandon a handshake.
    popToRootSignal: Int = 0,
) {
    val scope = rememberCoroutineScope()
    val appContext = LocalContext.current.applicationContext
    val startStep = LocalPairingStart.current
    val provided = LocalPairingController.current
    val controller = remember {
        provided ?: PairingController(
            DeviceWalletRegistry(), DeviceCoordinatorHolder, scope,
            startStep = startStep,
            // The REAL link slot + the unlocked app password: both the QR and BLE transports pair for real.
            sessions = SapSessionManagerHolder.manager,
            appPassword = { VaultSession.appPassword },
            appContext = appContext,
            nfcReadiness = { appContext.nfcReadiness() },
        )
    }
    // The roster is the authority, so it is read again whenever this flow is entered.
    var awaitingArrival by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (autoStartQr && controller.current == PairingStep.Peers) {
            // One serialized unit — a refresh() followed by a separate start would be refused by the
            // refresh's own busy flag and silently strand the user on the Peers screen.
            awaitingArrival = true
            controller.refreshThenStartQrPairing(card)
        } else if (autoStartBle && bleServiceUuidText != null && controller.current == PairingStep.Peers) {
            awaitingArrival = true
            controller.refreshThenStartBlePairing(bleServiceUuidText, card)
        } else if (autoStartNfc && card != null && controller.current == PairingStep.Peers) {
            awaitingArrival = true
            controller.refreshThenStartNfcPairing(card)
        } else {
            // A BLE arrival with no pair-me uuid is not an arrival (the flag is consumed, the roster shown): the
            // advertise step has nothing to air without a window, and refusing here beats a screen that would refuse
            // a moment later.
            if (autoStartQr || autoStartBle || autoStartNfc) onAutoStartConsumed()
            controller.refresh()
        }
    }

    // Who holds the link and when the one-shot arrival flag is cleared, in one effect, so their order is fixed.
    var seenSignal by remember { mutableStateOf(popToRootSignal) }
    LaunchedEffect(popToRootSignal) {
        if (popToRootSignal != seenSignal) {
            seenSignal = popToRootSignal
            controller.popToRoot()
        }
    }

    // A roster write made elsewhere (a sync stamping a desktop's last-seen time, a desktop asking to be forgotten)
    // re-reads the list quietly while the flow is on screen. The first value is skipped: the entry read above covers it.
    val rosterWrites by DeviceCoordinatorHolder.rosterWritesState.collectAsState()
    var seenRosterWrites by remember { mutableIntStateOf(rosterWrites) }
    LaunchedEffect(rosterWrites) {
        if (rosterWrites != seenRosterWrites) {
            seenRosterWrites = rosterWrites
            controller.reloadQuietly()
        }
    }

    val nfcCardWaits = controller.current == PairingStep.NfcTap
    LaunchedEffect(nfcCardWaits) { onNfcCardWaits(nfcCardWaits) }
    val walletChoice = controller.current is PairingStep.Grant
    LaunchedEffect(walletChoice) { onWalletChoice(walletChoice) }
    val linkOpen = controller.current.ownsTheLink()
    LaunchedEffect(linkOpen, controller.busy, awaitingArrival) {
        onLinkOpen(linkOpen)
        DeviceStatusHolder.reportPairing(linkOpen)
        // Resolved = the attempt reached a step that owns the link, or it finished without doing so (a
        // refusal, which leaves lastError on the Peers screen).
        if (awaitingArrival && (linkOpen || !controller.busy)) {
            awaitingArrival = false
            onAutoStartConsumed()
        }
    }
    // Leaving the flow (any route out, including the host swapping the root) abandons a live pairing: an endpoint
    // holding the device's Noise static must not outlive the screen that could finish it.
    DisposableEffect(Unit) {
        onDispose {
            // The flow is disposed by a tab switch and by the lock gate as well as by leaving, so the two
            // reports are cleared HERE rather than only on the way out: a held flag would outlive the
            // pairing it described and keep the phone unfindable.
            onLinkOpen(false)
            onNfcCardWaits(false)
            onWalletChoice(false)
            DeviceStatusHolder.reportPairing(false)
            controller.releaseOnDispose()
        }
    }

    BackHandler(enabled = controller.canGoBack) { controller.back() }

    val deviceFingerprint by DeviceCoordinatorHolder.identityState.collectAsState()
    when (val step = controller.current) {
        PairingStep.Peers -> PeersScreen(
            // Every half is real: the device's OWN identity comes from the DeviceCoordinator (observable,
            // so this recomposes when the identity activates asynchronously), the peers list is read from
            // the durable roster, and the wizard runs a genuine handshake over a live transport.
            deviceFingerprint = deviceFingerprint,
            state = controller.peersState,
            error = controller.lastError,
            notice = controller.lastNotice,
            onOpenPeer = { controller.goTo(PairingStep.PeerDetail(it)) },
            // Straight to the process-scoped seam rather than up through the host: the link this ends belongs to a
            // responder composed BELOW the navigation, so there is no ancestor of both to hoist it into — the same
            // reason the facts this screen reads come from a holder.
            onEndLink = LinkEndRequest::request,
            busy = controller.busy,
            onForgetPeer = { controller.forget(it) },
        )

        // The screen asks for the Bluetooth permission FIRST, then opens the pairing session.
        PairingStep.BleAdvertise -> BleAdvertiseScreen(
            controller = controller,
            onSasReady = { controller.onBleSasReady() },
            onCancel = { controller.back() },
        )

        PairingStep.QrPairing -> {
            val live = controller.qr
            if (live != null) {
                QrPairingScreen(
                    qr = live,
                    onSasReady = { controller.onQrSasReady() },
                    onCancel = { controller.cancelPairing() },
                )
            } else {
                QrPairingUnavailableScreen(onCancel = { controller.back() })
            }
        }

        PairingStep.NfcTap -> {
            // Every NFC switch, the shade's tile included, and every return to the tap step reads NFC again.
            LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { controller.nfcRechecked() }
            val context = LocalContext.current
            val nfcNow by remember(context) { context.nfcReadinessUpdates() }.collectAsState(initial = null)
            LaunchedEffect(nfcNow) { controller.nfcRechecked() }
            NfcTapScreen(
                error = controller.lastError,
                repairName = controller.nfcRepairName,
                onCancel = { controller.back() },
                nfc = controller.nfcState,
                onOpenNfcSettings = {
                    try {
                        context.startActivity(Intent(Settings.ACTION_NFC_SETTINGS))
                    } catch (_: ActivityNotFoundException) {
                        // No such page on this build: NFC stays reachable from the system's own settings.
                    }
                },
            )
        }

        PairingStep.SasCompare -> SasCompareScreen(
            sas = controller.sas,
            defaultPeerName = controller.pendingPeerName,
            busy = controller.busy,
            error = controller.lastError,
            onConfirm = { name -> controller.confirmSas(name) },
            onReject = { controller.rejectSas() },
            recordPending = controller.qr?.recordPending == true,
            onRetrySave = { name -> controller.retrySave(name) },
        )

        is PairingStep.Grant -> GrantAfterPairingScreen(
            peerName = controller.pendingPeerName,
            wallets = controller.wallets,
            selected = controller.grantSelection,
            busy = controller.busy,
            error = controller.lastError,
            onToggle = { controller.toggleGrant(it) },
            onShareAndSync = {
                // The transport and target are read BEFORE the callback: commitGrant runs the write
                // asynchronously, and the host will have swapped this flow out by then.
                val used = controller.transport
                val target = step.staticHex
                // An NFC sync is a tap the desktop starts: the card serves it from wherever the user is.
                if (used == PairingTransport.NFC) {
                    controller.commitNfcGrant()
                } else {
                    controller.commitGrant { onSyncNow(used, target) }
                }
            },
            onSkip = { controller.skipGrant() },
            notice = controller.lastNotice,
            replaceCandidates = controller.replaceCandidates,
            onReplace = { controller.replaceWith(it) },
            onKeepAll = { controller.keepAll() },
        )

        PairingStep.Success -> PairingDoneScreen(
            peerName = controller.pendingPeerName,
            onDone = { controller.toPeers() },
        )

        is PairingStep.PeerDetail -> {
            val peer = controller.peerById(step.peerId)
            if (peer == null) {
                LaunchedEffect(step.peerId) { controller.toPeers() }
            } else {
                PeerDetailScreen(
                    peer = peer,
                    wallets = controller.wallets,
                    busy = controller.busy,
                    error = controller.lastError,
                    notice = controller.lastNotice,
                    onToggleBinding = { controller.toggleBinding(peer, it) },
                    onSetProAllowed = { controller.setProAllowed(peer, it) },
                    onUnpair = { controller.forget(peer) },
                    onEndLink = LinkEndRequest::request,
                    onBack = { controller.back() },
                )
            }
        }
    }
}

/** The step the flow opens on. */
internal val LocalPairingStart = staticCompositionLocalOf<PairingStep> { PairingStep.Peers }

/** The controller the flow drives. */
internal val LocalPairingController = staticCompositionLocalOf<PairingController?> { null }
