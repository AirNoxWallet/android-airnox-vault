package app.airnox.vault.ui.session

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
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
import app.airnox.vault.device.RetiredDriverFence
import app.airnox.vault.device.SapSessionDriver
import app.airnox.vault.device.SapSessionManagerHolder
import app.airnox.vault.device.SessionParams
import app.airnox.vault.device.SessionPeerChoice
import app.airnox.vault.device.SlotBusy
import app.airnox.vault.device.StallPhase
import app.airnox.vault.device.StaticHex
import app.airnox.vault.transport.NativePeerStore
import app.airnox.vault.transport.QrCarousel
import app.airnox.vault.transport.QrScanStats
import app.airnox.vault.transport.RendezvousUuid
import app.airnox.vault.transport.SapQrCodec
import app.airnox.vault.transport.SapSession
import app.airnox.vault.ui.camera.CameraPermissionGate
import app.airnox.vault.ui.camera.QrCameraScanner
import app.airnox.vault.ui.components.BodyText
import app.airnox.vault.ui.components.FieldRow
import app.airnox.vault.ui.components.HintCard
import app.airnox.vault.ui.components.LowEmphasisButton
import app.airnox.vault.ui.components.NoticeTone
import app.airnox.vault.ui.components.PrimaryButton
import app.airnox.vault.ui.components.QrScanProgress
import app.airnox.vault.ui.components.QrSymbolImage
import app.airnox.vault.ui.components.ScreenScaffold
import app.airnox.vault.ui.components.SectionCaption
import app.airnox.vault.ui.components.QrBackingRow
import app.airnox.vault.ui.components.rememberQrBacking
import app.airnox.vault.ui.components.rememberQrFrameMs
import app.airnox.vault.ui.pairing.PeerRow
import app.airnox.vault.ui.pairing.uiPeer
import app.airnox.vault.wallet.VaultSession
import kotlinx.coroutines.channels.Channel
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import app.airnox.vault.ui.theme.Dimens

/** The session flow over animated QR, as the responder to a paired desktop. [namedDesktopHex] names it; otherwise
 * one paired desktop needs no asking and several put a picker first. */
@Composable
fun SessionResponderFlow(
    onExit: () -> Unit,
    namedDesktopHex: String? = null,
    // THE CAMERA, AS A SLOT (the scan-desktop entry's shape): production composes the real scanner behind
    // its permission gate; a test supplies a stand-in that drives the callbacks directly — the only way to
    // pin the card-answer pipe below, since CameraX cannot be composed headless.
    scanner: @Composable (onFrame: (ByteArray) -> Unit, onText: (String) -> Unit, onStats: (QrScanStats) -> Unit) -> Unit =
        { onFrame, onText, onStats ->
            CameraPermissionGate {
                QrCameraScanner(
                    onFrame = { frame -> onFrame(frame) },
                    onStats = onStats,
                    onText = onText,
                    modifier = Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(Dimens.radiusCard)),
                )
            }
        },
    // Where a pair-again answer goes once the desktop has read it. Null offers none.
    onPairAgain: (() -> Unit)? = null,
    // The sync straight after a pairing ([QrSessionScanTurn]'s afterPairing): says to press Sync, offers no pairing.
    afterPairing: Boolean = false,
    // Where a session the desktop stopped driving goes ([QrSessionResponderController.stalled]): out, with a notice,
    // told whether a signature left before ([QrSessionResponderController.releasedSignature]).
    onStalled: (Boolean) -> Unit = { _ -> onExit() },
    // The desktop's silence that ends the session.
    stallLimitMs: Long = StallPhase.QR_SESSION.limitMs,
    // Whether a session is opening or serving here: a desktop is chosen and no ending or error is shown; and whether a
    // signature is still unconfirmed ([QrSessionResponderController.signatureUnconfirmed]), whatever is shown. Both
    // false once the screen goes, so a lock over it can say what it ended on the screen the unlock comes back to.
    onLive: (Boolean, Boolean) -> Unit = { _, _ -> },
) {
    // A [UiMessage] like the error beside it, not a bare resource id: both are written from coroutines,
    // which are not compositions, and one shape for "what this screen is saying" beats two.
    var status by remember { mutableStateOf<UiMessage>(UiMessage.of(R.string.session_opening)) }
    var controller by remember { mutableStateOf<QrSessionResponderController?>(null) }
    // The driver THIS flow was granted by the manager — the ownership token its dispose releases. Kept
    // separately from the controller so a flow that was refused the slot (BUSY) releases NOTHING: an
    // unconditional release from a refused flow would close the very occupant that refused it.
    var ownedDriver by remember { mutableStateOf<SapSessionDriver?>(null) }
    var error by remember { mutableStateOf<UiMessage?>(null) }
    var ended by remember { mutableStateOf<SessionEnd?>(null) }
    // Bumped by [startOver]: the session-opening effect is keyed on it, so a bump re-opens a session with
    // the SAME desktop without this screen going away. A counter rather than a flag, because two consecutive
    // sessions must both re-run the effect. Saved, so a recreation claims the kept session under the same key.
    var generation by rememberSaveable { mutableStateOf(0) }
    // The session this one replaced released a signature whose receipt never came
    // ([QrSessionResponderController.signatureUnconfirmed]). Saved, so a recreation keeps the warning.
    var signedBefore by rememberSaveable { mutableStateOf(false) }
    var scanStats by remember { mutableStateOf(QrScanStats()) }
    var candidates by remember { mutableStateOf<List<NativePeerStore.Peer>>(emptyList()) }
    // Keyed as HEX, not as the array: Compose compares keys with ==, which for a ByteArray is reference equality, so
    // the effect below would silently re-run (and re-open, and be refused BUSY) the day the roster's getter starts
    // returning a defensive copy — which is this codebase's own house style.
    var chosen by rememberSaveable { mutableStateOf<String?>(null) }
    val scanned = remember { Channel<QrScanStats>(Channel.CONFLATED) }
    LaunchedEffect(Unit) { for (st in scanned) scanStats = st }
    // THE HOST CARD's answer (card-first re-sync) lives in the SCAN turn ([QrSessionScanTurn]); the flow's one
    // contribution is the desktop it is pinned to, decoded once. Null here means no card is ever answered.
    val pinnedStatic = remember(chosen) { chosen?.let(StaticHex::decode) }

    BackHandler { onExit() }

    // The frame time is the user's setting (Settings → SCANNING, the QR pairing reads the same one), re-read by
    // the tick loop before every pause, so a change made during a transfer takes the next frame.
    val frameMs by rememberUpdatedState(rememberQrFrameMs())

    // Resolve WHICH desktop this session is for, before anything is opened.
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
            is SessionPeerChoice.Ambiguous -> {
                candidates = choice.peers
                status = UiMessage.of(R.string.session_choose_desktop)
            }
        }
    }

    val live = chosen != null && ended == null && error == null
    val unconfirmed = signedBefore || controller?.signatureUnconfirmed == true
    LaunchedEffect(live, unconfirmed) { onLive(live, unconfirmed) }
    DisposableEffect(Unit) { onDispose { onLive(false, false) } }

    val host = LocalContext.current.hostActivity()

    // Open the session once a desktop is named, off-main (the identity unseal is ~1s Argon2id), then tick.
    // Keyed on [generation] too, so "Sign another" runs this again for the desktop already chosen.
    LaunchedEffect(chosen, generation) {
        val desktopStatic = chosen?.let(StaticHex::decode) ?: return@LaunchedEffect
        // A session this screen kept across a recreation of its activity ([RecreationKeep]) is claimed, not opened.
        val kept = RecreationKeep.main.claim<KeptQrSession>(QR_RESPONDER_SLOT, listOf(chosen, generation))
        val c = kept?.controller ?: run {
            val pw = VaultSession.appPassword
            if (pw == null) { error = SessionParams.LOCKED; return@LaunchedEffect }
            val ecc = SessionParams.QR_ECC
            // The previous screen's slot release is asynchronous: wait for it, so the next link is not refused as
            // busy.
            SapSessionManagerHolder.awaitPendingRelease()
            // Retired by a lock or an unpair before the manager closes the driver, so the tick loop stands down.
            val fence = RetiredDriverFence()
            val driver: SapSessionDriver? = runCatching {
                SapSessionManagerHolder.manager.open(
                    appPassword = pw,
                    connectedStatic = desktopStatic,
                    transport = SapSession.Transport.QR,
                    schemaMin = SessionParams.SCHEMA_MIN,
                    schemaMax = SessionParams.SCHEMA_MAX,
                    maxFramePayload = SapQrCodec.maxFramePayload(ecc),
                    maxMessageSize = SessionParams.MAX_MESSAGE_SIZE,
                    outboundFlush = QrSessionResponderController.lockFlush(fence),
                )
            }.getOrElse {
                // A cancellation is the dispose winning the race, not a failure — rethrow rather than paint
                // "StandaloneCoroutine was cancelled" into state on a screen already going down.
                if (it is kotlinx.coroutines.CancellationException) throw it
                error = UiMessage.ofRefusal(it, R.string.session_could_not_open)
                null
            }
            if (driver == null) {
                if (error == null) error = SlotBusy.line(SapSessionManagerHolder.manager)
                return@LaunchedEffect
            }
            ownedDriver = driver
            val c = QrSessionResponderController(
                link = driver.qrLink(),
                ecc = ecc,
                pump = { SapSessionManagerHolder.manager.pump() },
                currentPhase = { driver.phase() },
                seam = driver,
                verifySeam = driver,
                carousel = QrCarousel(),
                journal = driver.journal,
                stallLimitMs = stallLimitMs,
                fence = fence,
                signedBefore = signedBefore,
            )
            c.start()
            c
        }
        if (kept != null) ownedDriver = kept.driver
        controller = c
        status = UiMessage.of(R.string.session_scan_desktop_code)
        // One tick, one frame: this loop drives the carousel, at the frame time the user chose.
        opticalTickLoop(frameMs = { frameMs }) {
            if (c.tick()) {
                when {
                    // [startOver] let this session go under a tick: its stand-down is not the new session's ending.
                    controller !== c -> Unit
                    c.stalled -> onStalled(c.releasedSignature)
                    else -> ended = SessionEnd.of(c.phase, c.releasedSignature, ownedDriver?.syncCued == true)
                }
                true
            } else {
                false
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            val c = controller
            val d = ownedDriver
            val release = {
                // Abandon a held request FIRST (close() does it while the session is still alive), then release
                // the slot. Leaving it held would make the peer's next request answer ERROR(busy).
                c?.close()
                // Neither a composition-scoped launch, which would leak the slot, nor runBlocking, which would park
                // the main thread. It releases only the driver this flow owns.
                d?.let { SapSessionManagerHolder.releaseAsync(it) }
                Unit
            }
            // A recreation parks the open session, a held request and an approval in flight included, for the
            // rebuilt screen to claim; a screen left for good releases it at once.
            if (c != null && d != null) {
                val changing = host?.isChangingConfigurations == true
                RecreationKeep.main.letGo(
                    changing, QR_RESPONDER_SLOT, listOf(chosen, generation), KeptQrSession(c, d), release,
                )
            } else {
                release()
            }
        }
    }

    // Drops this screen's session and opens a fresh one with the same desktop. The release comes first, because there
    // is a single slot. The pairing and the replay floor stay.
    fun startOver() {
        controller?.close()
        ownedDriver?.let { SapSessionManagerHolder.releaseAsync(it) }
        ownedDriver = null
        controller = null
        scanStats = QrScanStats()
        error = null
        status = UiMessage.of(R.string.session_opening)
        ended = null
        generation++
    }

    // A held signing request TAKES OVER the screen: there is nothing to scan or show while the desktop waits
    // for an answer, and burying the question under the sync UI is how it gets answered without being read.
    val running = controller
    val held = running?.confirm?.request
    if (held != null) {
        // key() on the token so the slider's one-shot latch and drag offset are REBUILT when refresh swaps
        // one request for another: a finger already past the threshold must not release into the new one.
        key(held.token) {
            DeviceConfirmScreen(
                request = held,
                onApprove = { running.approve(held.token) },
                onReject = { running.confirm.reject(held.token) },
                onTimeout = { running.confirm.expire(held.token) },
            )
        }
        return
    }
    val fault = running?.confirm?.fault
    if (fault != null) {
        DeviceConfirmFaultScreen(fault, onGiveUp = { running.confirm.abandon() })
        return
    }
    // A held ADDRESS VERIFICATION takes over likewise (after a signing request, which is the weightier ask).
    val heldVerify = running?.verify?.request
    if (heldVerify != null) {
        key(heldVerify.token) {
            DeviceVerifyScreen(
                request = heldVerify,
                onAcknowledge = { running.verify.acknowledge(heldVerify.token) },
                onAbandon = { exit -> running.verify.abandon(exit.reason) },
            )
        }
        return
    }
    val verifyFault = running?.verify?.fault
    if (verifyFault != null) {
        // A seam this device cannot READ showed no address, so nobody declined one: busy.
        DeviceVerifyFaultScreen(verifyFault, onGiveUp = { running.verify.abandon(SapSession.FailReason.BUSY) })
        return
    }

    ScreenScaffold(
        title = stringResource(R.string.session_qr_title),
        onBack = onExit,
    ) {
        val err = error
        val done = ended
        running?.confirm?.let { c -> c.decision?.let { DeviceDecisionNotice(it, c.sent, c.refusal, about = c.decided) } }
        running?.verify?.outcome?.let { DeviceVerifyNotice(it) }
        val warnsOfBefore = SessionEnd.warnsOfTheSessionBefore(signedBefore, done)
        val replyUp = err == null && done == null && running?.turn == QrSessionResponderController.Turn.SHOW
        if (warnsOfBefore && !replyUp) HintCard(stringResource(SessionEnd.SIGNED_THEN_LOST), tone = NoticeTone.Warning)
        when {
            err != null -> HintCard(err.text(), tone = NoticeTone.Warning)
            done != null -> {
                HintCard(stringResource(done.message))
                if (done.canSignAnother) {
                    BodyText(stringResource(R.string.session_sign_another_hint))
                    PrimaryButton(stringResource(SessionEnd.SIGN_ANOTHER), onClick = {
                        signedBefore = false // said by now: on the turns before this ending, or by the ending
                        startOver()
                    })
                    Spacer8()
                    LowEmphasisButton(
                        stringResource(SessionEnd.FINISHED),
                        onExit,
                        Modifier.align(Alignment.CenterHorizontally),
                    )
                } else {
                    PrimaryButton(stringResource(SessionEnd.FINISHED), onExit)
                }
            }
            candidates.isNotEmpty() && chosen == null -> {
                HintCard(stringResource(R.string.session_pick_one_desktop))
                SectionCaption(stringResource(R.string.session_paired_desktops_caption))
                candidates.forEach { record ->
                    PeerRow(uiPeer(record), onClick = { chosen = StaticHex.encode(record.staticPub) })
                }
            }
            running == null -> HintCard(status.text())
            running.turn == QrSessionResponderController.Turn.SCAN -> QrSessionScanTurn(
                pinnedStatic = pinnedStatic,
                replies = running.replies,
                scanStats = scanStats,
                scanner = scanner,
                onFrame = { frame -> running.ingest(frame) },
                onStats = { st -> scanned.trySend(st) },
                // A session that has taken ANY message from the desktop has been placed by it: no offer.
                progressed = running.phase != SapSession.Phase.SETUP,
                onPairAgain = onPairAgain,
                afterPairing = afterPairing,
                startedOver = generation > 0,
                onCardAnswered = running::cardAnswered,
                quietScan = running.scanQuiet,
                onCameraBack = running::cameraBack,
                onCardAnswerRead = {
                    if (running.cardAnswerStartsOver) {
                        signedBefore = running.signatureUnconfirmed
                        startOver()
                    }
                },
            )
            running.turn == QrSessionResponderController.Turn.CONFIRM -> {
                // Only reachable for the tick between a decision landing and the request clearing.
                HintCard(stringResource(R.string.session_waiting_for_answer))
            }
            else -> {
                // A card that comes back on its own has to say why, or it reads as a fault: the controller
                // re-shows a reply the desktop never acknowledged (QrSessionResponderController.flipToScan).
                HintCard(stringResource(
                    if (running.reshowing) R.string.session_reply_shown_again
                    else R.string.session_hold_up_to_camera
                ))
                Box(
                    modifier = Modifier.fillMaxWidth().aspectRatio(1f).padding(vertical = Dimens.spaceM),
                    contentAlignment = Alignment.Center,
                ) {
                    running.symbol?.let {
                        QrSymbolImage(
                            symbol = it,
                            modifier = Modifier.fillMaxWidth().aspectRatio(1f),
                            backing = rememberQrBacking(),
                        )
                    }
                }
                // The desktop's camera is reading this screen now: the brightness that makes it readable is chosen here.
                QrBackingRow()
                // Under the code: above it, the warning pushes the code off a small screen, where no camera reads it.
                if (warnsOfBefore) HintCard(stringResource(SessionEnd.SIGNED_THEN_LOST), tone = NoticeTone.Warning)
                PrimaryButton(stringResource(R.string.session_card_answered_next), { running.flipToScan() })
                Spacer8()
                LowEmphasisButton(
                    stringResource(R.string.session_cancel),
                    onExit,
                    Modifier.align(Alignment.CenterHorizontally),
                )
            }
        }
    }
}

/** The one QR session a recreation keeps ([RecreationKeep]): the controller and the driver it was granted. */
private class KeptQrSession(val controller: QrSessionResponderController, val driver: SapSessionDriver)

private const val QR_RESPONDER_SLOT = "qr-responder"

@Composable private fun Spacer8() { Box(Modifier.height(Dimens.spaceM).fillMaxWidth()) }

/** An answer for the desktop's camera: [uri] as a square symbol, rendered once per text. */
@Composable
private fun QrAnswerSymbol(uri: String) {
    val symbol = remember(uri) { SapQrCodec.encodeText(uri, SessionParams.QR_ECC) }
    Box(
        modifier = Modifier.fillMaxWidth().aspectRatio(1f).padding(vertical = Dimens.spaceM),
        contentAlignment = Alignment.Center,
    ) {
        QrSymbolImage(
            symbol = symbol,
            modifier = Modifier.fillMaxWidth().aspectRatio(1f),
            backing = rememberQrBacking(),
        )
    }
    // Every answer is read by the desktop's camera, so each carries the brightness row under it.
    QrBackingRow()
}

/** The responder's SCAN turn: the camera on the desktop's code — or, when the desktop showed its HOST CARD instead
 * (a Sync pressed on this phone's record), the hello that answers it, until the user says the desktop has read it. */
@Composable
internal fun QrSessionScanTurn(
    pinnedStatic: ByteArray?,
    replies: Int,
    scanStats: QrScanStats,
    scanner: @Composable (onFrame: (ByteArray) -> Unit, onText: (String) -> Unit, onStats: (QrScanStats) -> Unit) -> Unit,
    onFrame: (ByteArray) -> Unit,
    onStats: (QrScanStats) -> Unit,
    ownStaticPub: suspend () -> ByteArray? = { DeviceCoordinatorHolder.identityPublic() },
    deriveKnownTag: (token: ByteArray, ownStaticPub: ByteArray) -> String = { t, own -> RendezvousUuid.forPeer(t, own) },
    // Whether the session has taken a message yet, and where a pair-again answer goes; null offers nothing.
    progressed: Boolean = false,
    onPairAgain: (() -> Unit)? = null,
    // The continuation straight after a pairing: the desktop has just placed this phone, so the turn says what to
    // press there and never offers a pairing.
    afterPairing: Boolean = false,
    // This session replaced one on the same screen, so it is not the first after the pairing: no "press Sync".
    startedOver: Boolean = false,
    waitMs: Long = HandshakeWait.QR_TOTAL_MS,
    nowMs: () -> Long = { SystemClock.elapsedRealtime() },
    // Each card answered (a new card included): the desktop is driving, so the session's silence window restarts.
    onCardAnswered: () -> Unit = {},
    deriveUnpairedTag: (token: ByteArray) -> String = { t -> RendezvousUuid.unpaired(t) },
    // The camera has decoded nothing for a while ([QrSessionResponderController.scanQuiet]): the hint toward the
    // desktop's way back to its code shows under it; [onCameraBack] starts that count again when the camera returns.
    quietScan: Boolean = false,
    onCameraBack: () -> Unit = {},
    // The person's tap that the desktop has read the answer, never the card read itself.
    onCardAnswerRead: () -> Unit = {},
) {
    val answer = remember(pinnedStatic) {
        pinnedStatic?.let { QrSessionCardAnswer(it, ownStaticPub, deriveKnownTag, deriveUnpairedTag) }
    }
    val texts = remember { Channel<String>(Channel.CONFLATED) }
    LaunchedEffect(answer) { if (answer != null) for (text in texts) answer.accept(text) }
    // The wait starts when this phone first ANSWERS the desktop's card, and a new card (a re-minted token) starts
    // it again. Nothing is offered before a card was answered: the pair-again answer echoes that card's token.
    LaunchedEffect(answer?.answeredCardKey) { if (answer?.answeredCardKey != null) onCardAnswered() }
    val wait = rememberHandshakeWait(
        key = answer?.answeredCardKey,
        totalMs = waitMs,
        progressed = progressed,
        canOfferExit = onPairAgain != null && !afterPairing && answer?.answeredCardKey != null,
        nowMs = nowMs,
    )
    var pairMe by remember(answer) { mutableStateOf<String?>(null) }
    val pairMeUri = pairMe
    if (pairMeUri != null && onPairAgain != null) {
        // The pair-me answer, under the same card: the desktop begins a pairing when it reads it.
        HintCard(stringResource(HandshakeWait.PAIR_AGAIN_HINT))
        QrAnswerSymbol(pairMeUri)
        PrimaryButton(stringResource(R.string.scan_continue_to_pairing), onPairAgain)
        return
    }
    if (wait.offered && answer != null) {
        PairAgainOffer(
            onPairAgain = { pairMe = answer.pairMeHelloUri() },
            onKeepWaiting = { wait.keepWaiting() },
        )
        return
    }
    val hello = answer?.helloUri
    // The camera goes down with the hello, and its tally with it: the counters that come back are the new
    // scanner's, not the card's decodes carried over as "not one of ours". Its quiet count starts when it is up.
    LaunchedEffect(hello) { if (hello != null) onStats(QrScanStats()) else onCameraBack() }
    if (hello != null) {
        // Routing, not presence — the card is replayable plaintext, so this says what the CODE asked, never
        // that the desktop in front of the phone is the one it names.
        HintCard(stringResource(R.string.session_card_answer_hint))
        QrAnswerSymbol(hello)
        PrimaryButton(stringResource(CARD_ANSWERED_BUTTON), {
            answer.dismiss()
            onCardAnswerRead()
        })
        return
    }
    if (afterPairing && !startedOver && !progressed) HintCard(stringResource(AFTER_PAIRING_PRESS_SYNC))
    HintCard(stringResource(R.string.session_point_the_camera))
    if (quietScan) HintCard(stringResource(R.string.session_scan_back_to_the_code))
    answer?.failure?.let { HintCard(it.text(), tone = NoticeTone.Warning) }
    scanner(onFrame, { text -> texts.trySend(text) }, onStats)
    QrScanProgress(scanStats)
    FieldRow(label = stringResource(R.string.session_replies_sent), value = replies.toString(), mono = true)
}

/** What the QR sync straight after a pairing says while it waits: the desktop starts it with Sync. */
@StringRes
internal val AFTER_PAIRING_PRESS_SYNC: Int = R.string.session_after_pairing_press_sync

/** The one control on the answer: the desktop has read the hello, back to scanning for its code. */
@StringRes
internal val CARD_ANSWERED_BUTTON: Int = R.string.session_card_answered
