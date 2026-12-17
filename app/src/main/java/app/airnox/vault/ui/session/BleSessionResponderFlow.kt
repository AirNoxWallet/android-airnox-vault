package app.airnox.vault.ui.session

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.airnox.vault.R
import app.airnox.vault.text.UiMessage
import app.airnox.vault.ui.components.text
import app.airnox.vault.device.DeviceCoordinatorHolder
import app.airnox.vault.device.SapSessionManagerHolder
import app.airnox.vault.device.SessionParams
import app.airnox.vault.device.SessionPeerChoice
import app.airnox.vault.device.StallPhase
import app.airnox.vault.device.StaticHex
import app.airnox.vault.transport.BlindHintKey
import app.airnox.vault.transport.DesktopPin
import app.airnox.vault.transport.NativePeerStore
import app.airnox.vault.transport.SapSession
import app.airnox.vault.ui.pairing.rememberBluetoothRadio
import java.util.UUID
import app.airnox.vault.ui.components.BodyText
import app.airnox.vault.ui.components.HintCard
import app.airnox.vault.ui.components.LowEmphasisButton
import app.airnox.vault.ui.components.PrimaryButton
import app.airnox.vault.ui.components.NoticeTone
import app.airnox.vault.ui.components.ScreenScaffold
import app.airnox.vault.ui.shell.DeviceStatusHolder
import app.airnox.vault.ui.components.SectionCaption
import app.airnox.vault.ui.pairing.BluetoothOffGate
import app.airnox.vault.ui.pairing.BluetoothOffGateState
import app.airnox.vault.ui.pairing.BluetoothOffRule
import app.airnox.vault.ui.pairing.BluetoothPermissionGate
import app.airnox.vault.ui.pairing.EnableBluetoothButton
import app.airnox.vault.ui.pairing.rememberBluetoothOffGate
import app.airnox.vault.ui.pairing.PeerRow
import app.airnox.vault.ui.pairing.uiPeer
import app.airnox.vault.ui.notify.LinkService
import app.airnox.vault.ui.notify.RequestNotifier
import app.airnox.vault.ui.notify.rememberNotificationLine
import app.airnox.vault.ui.shell.AppPresence
import app.airnox.vault.wallet.VaultSession
import kotlinx.coroutines.delay

/** The session flow over BLE: advertises the service and serves a paired desktop as the responder. A card that
 * nobody answers offers to pair again; a dropped link offers to stop waiting. */
@Composable
fun BleSessionResponderFlow(
    onExit: () -> Unit,
    // Where an ENDED session goes to wait again: the card-free responder, shown ([BleResponderScreen.CardRouted]
    // waits again as that responder). No default: a host that forgot it would rebuild nothing.
    onFindableAgain: () -> Unit,
    namedDesktopHex: String? = null,
    // The derived rendezvous UUID to advertise under, as canonical text. Nullable because it crosses saved state: a
    // null or unreadable value is refused on screen, never replaced by a fixed UUID.
    serviceUuidText: String?,
    // Where "Pair again" goes: to the pairing under the same card. Null offers none.
    onPairAgain: (() -> Unit)? = null,
    // Where a session the desktop stopped driving goes ([BleSessionResponderController.stalled]): out, with a notice,
    // told whether a signature left before ([BleSessionResponderController.releasedSignature]).
    onStalled: (StallPhase, Boolean) -> Unit = { _, _ -> onExit() },
    // Each session's ending and its handshake's end, for the host to keep the ending past the hand-over to the card-free
    // screen ([BleSessionRunning]'s own).
    onEnded: (Int) -> Unit = {},
    onOpened: () -> Unit = {},
    // TEST-ONLY: every controller the running session builds, handed through to [BleSessionRunning]'s own seam.
    onControllerForTest: (BleSessionResponderController) -> Unit = {},
) {
    // The window first: with no derived UUID there is nothing to advertise. It is parsed fail-closed, so a corrupted
    // restore shows an error instead of crashing.
    val serviceUuid = remember(serviceUuidText) { parseServiceUuidOrNull(serviceUuidText) }
    if (serviceUuid == null) {
        BackHandler { onExit() }
        ScreenScaffold(
            title = stringResource(R.string.session_ble_card_routed_title),
            onBack = onExit,
            footer = {
                LowEmphasisButton(
                    stringResource(R.string.session_done),
                    onExit,
                    Modifier.align(Alignment.CenterHorizontally),
                )
            },
        ) {
            HintCard(stringResource(NO_WINDOW_TO_ADVERTISE), tone = NoticeTone.Warning)
        }
        return
    }
    var error by remember { mutableStateOf<UiMessage?>(null) }
    var candidates by remember { mutableStateOf<List<NativePeerStore.Peer>>(emptyList()) }
    // Keyed as HEX, not as the array: Compose compares keys with ==, i.e. reference equality for a ByteArray, so the
    // controller would be silently rebuilt the day the roster's getter starts returning a defensive copy — and a
    // rebuilt GATT peripheral is how a session ends up advertising twice.
    var chosen by rememberSaveable { mutableStateOf<String?>(null) }

    BackHandler { onExit() }

    LaunchedEffect(Unit) {
        if (VaultSession.appPassword == null) { error = SessionParams.LOCKED; return@LaunchedEffect }
        val peers = runCatching { DeviceCoordinatorHolder.pairedPeers() }.getOrElse {
            error = UiMessage.ofRefusal(it, R.string.session_could_not_read_desktops)
            return@LaunchedEffect
        }
        when (val choice = SessionPeerChoice.resolve(peers, namedDesktopHex?.let(StaticHex::decode))) {
            SessionPeerChoice.None -> error = SessionParams.NOT_PAIRED
            SessionPeerChoice.Unknown -> error = SessionParams.NOT_THIS_DESKTOP
            is SessionPeerChoice.Single -> chosen = StaticHex.encode(choice.peer.staticPub)
            is SessionPeerChoice.Ambiguous -> candidates = choice.peers
        }
    }

    val desktopStatic = chosen
    if (desktopStatic == null) {
        ScreenScaffold(
            title = stringResource(R.string.session_ble_card_routed_title),
            onBack = onExit,
            footer = {
                LowEmphasisButton(
                    stringResource(R.string.session_done),
                    onExit,
                    Modifier.align(Alignment.CenterHorizontally),
                )
            },
        ) {
            val err = error
            when {
                err != null -> HintCard(err.text(), tone = NoticeTone.Warning)
                candidates.isNotEmpty() -> {
                    HintCard(stringResource(R.string.session_pick_one_desktop))
                    SectionCaption(stringResource(R.string.session_paired_desktops_caption))
                    candidates.forEach { record ->
                        PeerRow(uiPeer(record), onClick = { chosen = StaticHex.encode(record.staticPub) })
                    }
                }
                else -> BodyText(stringResource(R.string.session_reading_desktops))
            }
        }
        return
    }

    // THE CARD-ROUTED SESSION RUNS WHILE THE APP IS AWAY: a held request is announced in a notification, a request
    // held past the auto-lock time locks the app, and the link's foreground service keeps the stopped app from
    // freezing.
    val appContext = LocalContext.current.applicationContext
    val host = LocalContext.current.hostActivity()
    val notifier = remember(appContext) {
        RecreationKeep.main.claim(NOTIFIER_SLOT, appContext)
            ?: RequestNotifier(appContext, inForeground = { AppPresence.foreground })
    }
    DisposableEffect(notifier) {
        val stopListening = AppPresence.listen(notifier::onPresence)
        onDispose {
            stopListening()
            val changing = host?.isChangingConfigurations == true
            RecreationKeep.main.letGo(changing, NOTIFIER_SLOT, appContext, notifier, notifier::clear)
        }
    }
    BleSessionRunning(
        desktopStatic,
        serviceUuid,
        onExit,
        onFindableAgain = onFindableAgain,
        onPairAgain = onPairAgain,
        announcer = notifier,
        heldLock = AppPresence,
        holdsLinkService = true,
        notificationsLine = rememberNotificationLine(),
        onStalled = onStalled,
        onEnded = onEnded,
        onOpened = onOpened,
        onControllerForTest = onControllerForTest,
    )
}

/** The session itself, for the desktop the caller NAMED. Split out so the controller's key is the static and its
 * lifetime is this screen's: a controller built before the peer was resolved would have had to be rebound, and a
 * rebound GATT peripheral is how a session ends up advertising for the wrong desktop. */
@Composable
internal fun BleSessionRunning(
    // The desktop this session answers as, when the caller knows it (one paired desktop, or a card that
    // named one). NULL is the card-free several-desktops case: the session waits to be named by a routing
    // hint on the link, out of [candidateStaticsHex].
    desktopStaticHex: String?,
    serviceUuid: UUID,
    onExit: () -> Unit,
    // WHERE AN ENDED SESSION GOES WHEN IT WAITS AGAIN AS THE CARD-FREE RESPONDER ([WaitAgainAs.CardFree]): the host
    // shows that responder.
    onFindableAgain: () -> Unit = onExit,
    // The statics a routing hint may name when [desktopStaticHex] is null — every desktop this phone is
    // paired with. Ignored otherwise: a phone that already knows cannot be redirected ([DesktopPin]).
    candidateStaticsHex: List<String> = emptyList(),
    // What a blind routing hint is resolved under: the card-free screen's bucket, which also keys [serviceUuid].
    blindHint: BlindHintKey? = null,
    // WHETHER THE SESSION MAY BE REBUILT UNDER THE USER. Busy is a central on the link, or a question / outcome
    // notice the user still has in front of them — the same things the radio re-arm refuses to tear down
    // ([BleSessionReArm.holdsUserState]).
    onBusyChanged: (Boolean) -> Unit = {},
    // WHICH screen this is: its title, whether an ended session re-arms itself, and what it tells the user
    // while it waits — all three together, so the two screens cannot drift apart one field at a time.
    screen: BleResponderScreen = BleResponderScreen.CardRouted,
    // WHETHER ANY OF THIS IS ON SCREEN. The card-routed screen is only ever entered deliberately and leaves this
    // true.
    visible: Boolean = true,
    // ...and the one thing a host must hear while nothing is drawn: the device is WAITING on a person. See
    // [ResponderArming.comesForward] for what the host does about it.
    onDeviceIsAsking: (Boolean) -> Unit = {},
    // THE FORGOTTEN DESKTOP ([HandshakeWait]): where "Pair again" goes, null for none — and offered only by a screen
    // that has a pairing to offer ([BleResponderScreen.offersPairAgain]).
    onPairAgain: (() -> Unit)? = null,
    // The wait's clock, a seam so a test can move it together with the composition's.
    nowMs: () -> Long = { SystemClock.elapsedRealtime() },
    // WHAT RUNS WHILE THE APP IS AWAY, the card-routed screen's alone: who hears about a held request whether or not it
    // is drawn, whether the app locks rather than hold one past the auto-lock time, whether the link's foreground
    // service keeps a stopped app unfrozen while the session runs, and the line about notifications.
    announcer: HeldRequestAnnouncer = HeldRequestAnnouncer.NONE,
    heldLock: HeldRequestLock = HeldRequestLock.NEVER,
    holdsLinkService: Boolean = false,
    @StringRes notificationsLine: Int? = null,
    // Where a stall goes ([BleSessionResponderController.stalled]): an unstarted sync after a grant, and on a screen
    // that [BleResponderScreen.stallLeaves], every other one; with whether a signature left before it.
    onStalled: (StallPhase, Boolean) -> Unit = { _, _ -> },
    // The card-free screen just after "Share and sync": it waits for the desktop at most [StallPhase.SYNC_AFTER_GRANT].
    syncAfterGrant: Boolean = false,
    // THE LAST ENDING ABOVE THE WAIT, kept by the host ([app.airnox.vault.HostRoute.keptEnding]) so that neither a lock
    // nor a rebuilt screen takes it: each session's ending goes to [onEnded], a session past its handshake to [onOpened].
    @StringRes keptEnding: Int? = null,
    onEnded: (Int) -> Unit = {},
    onOpened: () -> Unit = {},
    // TEST-ONLY: the controller this screen built, so a test can deliver its peripheral's GATT callbacks.
    onControllerForTest: (BleSessionResponderController) -> Unit = {},
) {
    val title = screen.title
    val rearmAfterEnd = screen.rearmsAfterEnd
    val appContext = LocalContext.current.applicationContext
    // Keyed on the HEX and decoded INSIDE the remember: a ByteArray key is compared by reference, so decoding at the
    // call site would hand `remember` a fresh array every recomposition and rebuild the controller — tearing down a
    // live GATT peripheral and session, then advertising again.
    val pinKey = desktopStaticHex ?: candidateStaticsHex.joinToString(",")
    val pin = remember(pinKey) {
        val decode = { hex: String ->
            StaticHex.decode(hex)?.takeIf { it.size == SessionPeerChoice.STATIC_SIZE }
        }
        if (desktopStaticHex != null) {
            decode(desktopStaticHex)?.let(DesktopPin::single)
        } else {
            candidateStaticsHex.mapNotNull(decode).takeIf { it.isNotEmpty() }?.let(DesktopPin::awaitingName)
        }
    }
    if (pin == null) {
        // Unreachable from the flows above (both encode roster records' own statics), but this is the value
        // a session would be PINNED to, so it fails closed and says so rather than opening on garbage.
        ScreenScaffold(title = stringResource(title), onBack = onExit) {
            HintCard(SessionParams.NOT_THIS_DESKTOP.text(), tone = NoticeTone.Warning)
        }
        return
    }
    // The UUID keys the controller together with the static. On a change the old controller is released before the
    // new one starts.
    var generation by rememberSaveable(pinKey, serviceUuid) { mutableStateOf(0) }
    // Leaving abandons a held request, flushes it, and releases the session and the single slot: an endpoint must not
    // outlive its screen. The workspace's status facts go with it: a `connected` that outlived the controller that set
    // it would name a desktop that is gone. A recreation keeps all of it for the rebuilt screen ([RecreationKeep]).
    val host = LocalContext.current.hostActivity()
    val keptKey = listOf(screen, pinKey, serviceUuid, generation)
    val controller = remember(keptKey) {
        RecreationKeep.main.claim(RESPONDER_SLOT, keptKey) ?: BleSessionResponderController(
            context = appContext,
            sessions = SapSessionManagerHolder.manager,
            appPassword = { VaultSession.appPassword },
            pin = pin,
            blindHint = blindHint,
            serviceUuid = serviceUuid,
            announcer = announcer,
            heldLock = heldLock,
            nowMs = nowMs,
        )
    }
    DisposableEffect(controller) {
        onDispose {
            val changing = host?.isChangingConfigurations == true
            RecreationKeep.main.letGo(changing, RESPONDER_SLOT, keptKey, controller) {
                controller.close()
                DeviceStatusHolder.clearSession()
            }
        }
    }
    var done by remember(controller) { mutableStateOf(false) }
    // Waiting again after an ended session, by itself or on "Wait for another". A card-routed screen must not
    // advertise its spent card's shape again: no desktop listens for it.
    val waitAgain = {
        BleSessionReArm.waitAgain(
            screen.waitsAgainAs,
            close = controller::close,
            rebuildHere = { generation++ },
            handOver = onFindableAgain,
        )
    }

    // Reported on every change of the facts it is made of, never polled: a caller that re-keys this screen
    // between two polls would otherwise cut a session that had just connected.
    val facts = controller.heldFacts
    val holdsUserState = facts.holdsUserState
    // A central mid-open (the unseal, or the wait for its routing hint) is busy too: a roll then would cut it.
    val busy = controller.linkUp || controller.centralConnected || holdsUserState
    LaunchedEffect(busy) { onBusyChanged(busy) }

    // NO NOTICE PINS THE CARD-FREE SCREEN FOREVER ([BleSessionReArm.noticeExpires]). Declared here, above every
    // early return below, so a confirm screen taking over the composition cannot cancel the countdown mid-way. A
    // question arriving takes the effect out of the composition; the next notice brings it back with a fresh minute.
    val noticeExpires = BleSessionReArm.noticeExpires(
        autoClear = screen.clearsNotices,
        outcomeNotice = facts.outcomeNotice || facts.deliveryFailed,
        heldQuestionOrFault = facts.heldQuestion || facts.heldFault,
    )
    if (noticeExpires) {
        LaunchedEffect(controller) {
            delay(BleSessionReArm.NOTICE_MS)
            controller.dismissNotices()
        }
    }
    // Done on the card-free screen takes its notices down at once, so the responder waits again without the minute.
    val onDone = {
        if (screen.clearsNotices) controller.dismissNotices()
        onExit()
    }

    // Whether this phone's own radio went off, the one thing it knows for certain about an unexplained end. It never
    // changes trust or forgets a peer.
    val radio = rememberBluetoothRadio()
    val bluetoothOff = radio.off
    // "Enable Bluetooth" under the status line while the radio is off. It gates nothing: the controller keeps
    // running.
    val bluetoothGate = rememberBluetoothOffGate(radio)

    // A desktop that forgot this phone never answers its advertisement, so after a while the screen offers to pair
    // again: never once a desktop has found the phone, and never while the radio is off.
    val pairAgain = onPairAgain.takeIf { screen.offersPairAgain }
    // A DESKTOP THAT FOUND THIS PHONE AND THEN DROPPED THE LINK with no goodbye (its window closed under it): the wait
    // starts again on every such drop, keyed on the count, and what it offers is to stop waiting, never a pairing.
    val linkLost = controller.linksLost > 0
    val wait = rememberHandshakeWait(
        key = controller to controller.linksLost,
        totalMs = HandshakeWait.BLE_TOTAL_MS,
        progressed = done || controller.centralConnected || (controller.desktopFound && !linkLost),
        // Both offers (pair again, and the stop after a dropped link) belong to a screen scanned into a card, which
        // always has its pair-me route; the card-free screen waits for desktops by design.
        canOfferExit = pairAgain != null && !bluetoothOff,
        nowMs = nowMs,
    )
    LaunchedEffect(controller) { onControllerForTest(controller) }

    // WHAT THE WORKSPACE'S TOP BAR READS.
    LaunchedEffect(controller.advertising) { DeviceStatusHolder.reportAdvertising(controller.advertising) }
    LaunchedEffect(controller.centralConnected) {
        DeviceStatusHolder.reportCentralConnected(controller.centralConnected)
    }
    // ...and the link's ongoing notice reads the same fact: "linked" only while a desktop is connected, never while the
    // session waits for one (before the first connection, or after a dropped link).
    if (holdsLinkService) {
        LaunchedEffect(controller.centralConnected) { LinkService.show(appContext, controller.centralConnected) }
    }

    // The user asked for this link to end.
    OnLinkEndRequested(controller.centralConnected) {
        controller.close()
        generation++
    }

    // A Bluetooth power cycle takes the GATT server and the advertisement down with the adapter and tells this app
    // nothing, so the off edge tells the controller (`adapterWentOff`: the central left, nothing advertises); it only
    // withdraws, never signs. See [BleSessionReArm] for what this refuses to tear down.
    var radioWentOff by remember(controller) { mutableStateOf(!radio.on) }
    LaunchedEffect(radio, controller.heldFacts.holdsUserState) {
        if (radio.off) {
            controller.adapterWentOff()
            radioWentOff = true
            return@LaunchedEffect
        }
        val rebuild = BleSessionReArm.afterRadioReturn(
            radioWentOff = radioWentOff,
            radioOn = radio.on,
            sessionEnded = done,
            // The CONTENTS, never the holders: confirm and verify are non-null for the whole session, so
            // testing them for null refuses every re-arm forever (it did, on the first live attempt).
            holdsUserState = controller.heldFacts.holdsUserState,
        )
        if (rebuild) {
            radioWentOff = false
            // close() BEFORE the bump, as the second exit does: it stops the dead advertisement, abandons
            // anything held and registers the slot release the next start() waits on. Idempotent, so the
            // release on the key change doing it again is harmless.
            controller.close()
            generation++
        }
    }

    BluetoothPermissionGate(title, exit = R.string.session_done, onExit, help = screen.help, visible = visible) {
        // Advertise + observe once the permission is held. The peripheral drives frames on the DRIVE THREAD (phone
        // health F), so the tick only POSTS a read and the terminal answer comes back as state — this loop must
        // therefore read [BleSessionResponderController.terminal] rather than a return value.
        LaunchedEffect(controller) {
            // Cleared HERE rather than at the tap, so the flag can never outlive the controller it described:
            // a fresh endpoint has not ended, whatever the last one did.
            done = false
            // Held for exactly the life of the serving loop: an ended or rebuilt session lets the process go.
            val releaseLink = if (holdsLinkService) LinkService.hold(appContext) else null
            try {
                controller.start()
                while (!controller.terminal) {
                    controller.tick()
                    delay(SessionParams.TICK_MS)
                }
                // A stall on a screen that leaves goes out with its notice; anything else is this screen's ending.
                val stalledBy = controller.stalled
                if (stalledBy != null && screen.stallLeaves) {
                    onStalled(stalledBy, controller.releasedSignature)
                } else {
                    done = true
                }
            } finally {
                releaseLink?.invoke()
            }
        }

        // HOW LONG IT WAITS FOR A DESKTOP: after "Share and sync" the grant's window, else the screen's own, if any.
        val awaited = if (syncAfterGrant) StallPhase.SYNC_AFTER_GRANT else screen.unanswered
        // The grant's window counts from "Share and sync": a controller rebuilt for a new bucket keeps what was spent.
        val grantSinceMs = rememberSaveable(syncAfterGrant) { if (syncAfterGrant) nowMs() else 0L }
        LaunchedEffect(controller, awaited) {
            // Leaving the wait after "Share and sync" ends its window, so the next grant waits a whole one.
            if (awaited != StallPhase.SYNC_AFTER_GRANT) controller.endAwait(StallPhase.SYNC_AFTER_GRANT)
            val since = grantSinceMs.takeIf { awaited == StallPhase.SYNC_AFTER_GRANT }
            awaited?.let { controller.awaitCentral(it, since) }
        }
        // An unstarted sync leaves at once, the responder still findable; every other stall ends the loop above.
        val stall = controller.stalled
        LaunchedEffect(stall) { if (stall == StallPhase.SYNC_AFTER_GRANT) onStalled(stall, false) }

        // WHAT A HOST NEEDS TO HEAR while this is not on screen at all: the device is waiting on a person.
        // Read from INSIDE the gate and ABOVE every branch below, so it is the same fact those branches act
        // on — a screen that never renders must not be the reason a question goes unseen.
        val deviceIsAsking = controller.confirm?.request != null || controller.verify?.request != null ||
            controller.confirm?.fault != null || controller.verify?.fault != null
        LaunchedEffect(deviceIsAsking) { onDeviceIsAsking(deviceIsAsking) }
        // The ended state is ONE decision, taken in one place, exactly as the QR flow takes its own — what
        // the user is told and whether a second exit is worth offering come out together, so a screen cannot
        // say "the desktop unpaired" and still offer to wait for it.
        val ending = if (!done) null else {
            SessionEnd.overBluetooth(
                controller.phase, bluetoothOff, controller.stalled, controller.releasedSignature, controller.syncFinished,
            )
        }
        // The card-free screen waits again by itself. This must stay above the visibility check below, or a responder
        // nobody looks at would serve only one session.
        val autoRearm = ending != null &&
            BleSessionReArm.afterSessionEnd(rearmAfterEnd, ending.canSignAnother, holdsUserState)
        if (autoRearm) {
            LaunchedEffect(controller) {
                delay(BleSessionReArm.REARM_AFTER_END_MS)
                waitAgain()
            }
        }
        // THE LAST ENDING STAYS above the wait that follows it (only the card-free screen waits here again after one)
        // until a desktop's session opens here or the person leaves: a re-arm or a bucket roll would take it unread,
        // and so would a desktop that connects and never finishes its handshake.
        LaunchedEffect(controller, controller.phase) {
            if (controller.phase == SapSession.Phase.OPERATIONAL) onOpened()
        }
        val endingMessage = ending?.message
        LaunchedEffect(controller, endingMessage) { endingMessage?.let(onEnded) }

        // ...and from here down is drawing, which an unseen responder does none of. Deliberately BELOW the
        // start/tick effect above: put this any higher and an armed responder would advertise nothing.
        if (!visible) return@BluetoothPermissionGate

        // A held signing request TAKES OVER the screen: burying "do you want to sign this?" under a progress
        // line is how it gets answered without being read.
        val held = controller.confirm?.request
        if (held != null) {
            // key() on the token so the slider's one-shot latch is rebuilt when one request replaces another.
            key(held.token) {
                // OPENED once the person has it in front of them ([rememberHeldRequestOpenedAt]): from then the
                // controller's deadline is this window's end, the one the screen counts down from the same stamp
                // ([HeldRequestWatch]). Until then nothing of it is drawn, and the open-by bound runs.
                val openedAtMs = rememberHeldRequestOpenedAt(held.token, nowMs)
                if (openedAtMs != null) {
                    val windowMs = rememberHeldRequestWindowMs()
                    LaunchedEffect(held.token) {
                        controller.opened(HeldKind.SIGNATURE, held.token, openedAtMs, windowMs)
                    }
                    DeviceConfirmScreen(
                        request = held,
                        onApprove = { controller.approve(held.token) },
                        onReject = { controller.reject(held.token) },
                        onTimeout = { controller.expire(held.token) },
                        windowMs = windowMs,
                        nowMs = nowMs,
                        startedAtMs = openedAtMs,
                    )
                }
            }
            return@BluetoothPermissionGate
        }
        val fault = controller.confirm?.fault
        if (fault != null) {
            DeviceConfirmFaultScreen(fault, onGiveUp = { controller.giveUp() })
            return@BluetoothPermissionGate
        }
        // A held ADDRESS VERIFICATION takes over likewise (after a signing request, the weightier ask).
        val heldVerify = controller.verify?.request
        if (heldVerify != null) {
            key(heldVerify.token) {
                // Opened as a signature is, above.
                val openedAtMs = rememberHeldRequestOpenedAt(heldVerify.token, nowMs)
                if (openedAtMs != null) {
                    val windowMs = rememberHeldRequestWindowMs()
                    LaunchedEffect(heldVerify.token) {
                        controller.opened(HeldKind.VERIFY, heldVerify.token, openedAtMs, windowMs)
                    }
                    DeviceVerifyScreen(
                        request = heldVerify,
                        onAcknowledge = { controller.acknowledgeVerify(heldVerify.token) },
                        onAbandon = { exit -> controller.giveUpVerify(exit.reason) },
                        windowMs = windowMs,
                        nowMs = nowMs,
                        startedAtMs = openedAtMs,
                    )
                }
            }
            return@BluetoothPermissionGate
        }
        val verifyFault = controller.verify?.fault
        if (verifyFault != null) {
            // A seam this device cannot READ showed no address, so nobody declined one: busy.
            DeviceVerifyFaultScreen(verifyFault, onGiveUp = { controller.giveUpVerify(SapSession.FailReason.BUSY) })
            return@BluetoothPermissionGate
        }

        ScreenScaffold(
            title = stringResource(title),
            onBack = onExit,
            help = screen.help,
            footer = {
                LowEmphasisButton(
                    stringResource(if (ending != null) SessionEnd.FINISHED else R.string.session_done),
                    onDone,
                    Modifier.align(Alignment.CenterHorizontally),
                )
            },
        ) {
            // The stack's refusal on a radio that is not on is left to the status line below.
            controller.lastError?.takeIf { BleSessionStatusLine.showsLastError(it, radioOn = radio.on) }?.let {
                HintCard(it.text(), tone = NoticeTone.Warning)
            }
            notificationsLine?.let { HintCard(stringResource(it)) }
            controller.confirm?.let { c ->
                c.decision?.let { DeviceDecisionNotice(it, c.sent, c.refusal, about = c.decided, delivered = c.delivered) }
            }
            controller.verify?.outcome?.let { DeviceVerifyNotice(it) }
            if (controller.deliveryFailed) {
                HintCard(stringResource(R.string.session_answer_not_sent), tone = NoticeTone.Danger)
            }
            if (ending != null) {
                BodyText(stringResource(ending.message))
                if (autoRearm) {
                    HintCard(stringResource(WAITING_AGAIN_SHORTLY))
                    return@ScreenScaffold
                }
                // The finished endpoint is dropped BEFORE another is asked for ([BleSessionReArm.waitAgain]);
                // close() is idempotent, so the dispose doing it again is safe.
                SessionEndActions(ending, bluetoothGate, onWaitForAnother = { waitAgain() })
                return@ScreenScaffold
            }
            if (wait.offered && linkLost) {
                GiveUpOffer(
                    onGiveUp = { waitAgain() },
                    onKeepWaiting = { wait.keepWaiting() },
                    sentence = HandshakeWait.LINK_LOST_NOT_BACK,
                )
                return@ScreenScaffold
            }
            if (wait.offered && pairAgain != null) {
                PairAgainOffer(onPairAgain = pairAgain, onKeepWaiting = { wait.keepWaiting() })
                return@ScreenScaffold
            }
            keptEnding?.let { HintCard(stringResource(it)) }
            // A mid-session drop is deliberately NOT terminal — the session stays recoverable and the screen keeps
            // waiting for the desktop to come back — so the radio going off lands HERE, on the waiting line, far more
            // often than it lands on an ending.
            BodyText(
                stringResource(
                    BleSessionStatusLine.overBluetooth(
                        screen = screen,
                        centralConnected = controller.centralConnected,
                        bluetoothOff = bluetoothOff,
                        advertising = controller.advertising,
                    ),
                ),
            )
            if (BluetoothOffRule.offersEnable(bluetoothGate.readiness)) EnableBluetoothButton(bluetoothGate)
            HintCard(stringResource(screen.waitingHint))
        }
    }
}

/** An ended session's way on: "Wait for another", or "Enable Bluetooth" while the radio is off, because a
 * peripheral built then has no advertiser for its whole life. */
@Composable
internal fun SessionEndActions(ending: SessionEnd, gate: BluetoothOffGateState, onWaitForAnother: () -> Unit) {
    if (!ending.canSignAnother) return
    BluetoothOffGate(gate) {
        HintCard(stringResource(SessionEnd.ADVERTISE_AGAIN_EXPLANATION))
        PrimaryButton(stringResource(SessionEnd.WAIT_FOR_ANOTHER), onClick = onWaitForAnother)
    }
}

/** Parses a saved rendezvous UUID; null for anything malformed or absent, because the text crosses saved state. */
internal fun parseServiceUuidOrNull(text: String?): UUID? =
    text?.let { runCatching { UUID.fromString(it) }.getOrNull() }

/** The one BLE responder a recreation keeps ([RecreationKeep]): the card-routed and card-free screens share it. */
internal const val RESPONDER_SLOT = "ble-responder"

/** The card-routed screen's request notifier, kept beside its controller. */
private const val NOTIFIER_SLOT = "ble-request-notifier"

/** What the card-free screen says between an ending and advertising again ([BleSessionReArm.afterSessionEnd]). */
@StringRes
internal val WAITING_AGAIN_SHORTLY: Int = R.string.session_rearming

/** The one message for "this screen has no window to advertise into", and the way forward. */
@StringRes
internal val NO_WINDOW_TO_ADVERTISE: Int = R.string.session_no_card_to_answer
