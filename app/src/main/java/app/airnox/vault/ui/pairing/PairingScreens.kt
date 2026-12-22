package app.airnox.vault.ui.pairing

import app.airnox.vault.transport.NfcReadiness
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.res.pluralStringResource
import app.airnox.vault.text.ProtocolText
import app.airnox.vault.ui.shell.AppPresence
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.annotation.StringRes
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.padding
import app.airnox.vault.R
import app.airnox.vault.text.UiMessage
import app.airnox.vault.ui.components.text
import app.airnox.vault.ui.camera.CameraPermissionGate
import app.airnox.vault.ui.camera.QrCameraScanner
import app.airnox.vault.device.SapPairingDriver
import app.airnox.vault.transport.QrScanStats
import app.airnox.vault.transport.SapPairingSession
import app.airnox.vault.ui.components.BodyText
import app.airnox.vault.ui.components.FieldRow
import app.airnox.vault.ui.components.LabeledTextField
import app.airnox.vault.ui.components.QrScanProgress
import app.airnox.vault.ui.components.QrSymbolImage
import app.airnox.vault.ui.components.EmptyState
import app.airnox.vault.ui.components.HelpTopic
import app.airnox.vault.ui.components.HintCard
import app.airnox.vault.ui.components.LowEmphasisButton
import app.airnox.vault.ui.components.MonoText
import app.airnox.vault.ui.components.NoticeTone
import app.airnox.vault.ui.components.PrimaryButton
import app.airnox.vault.ui.components.ScreenScaffold
import app.airnox.vault.ui.shell.WorkspaceScaffold
import app.airnox.vault.ui.components.SectionCaption
import app.airnox.vault.ui.components.rememberQrBacking
import app.airnox.vault.ui.components.rememberQrFrameMs
import app.airnox.vault.ui.components.QrBackingRow
import app.airnox.vault.ui.session.opticalTickLoop
import app.airnox.vault.ui.components.middleTruncate
import app.airnox.vault.ui.shell.DeviceStatusHolder
import app.airnox.vault.ui.theme.AirNoxTheme
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import app.airnox.vault.ui.theme.Dimens
import app.airnox.vault.ui.scan.ScanDesktopController
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import app.airnox.vault.ui.components.dropObscuredTouches

@Composable
fun PeersScreen(
    deviceFingerprint: String?,
    state: PairingController.PeersState,
    // WHAT WENT WRONG, on the screen the failure LANDS on. The controller's own note on the unpair path says the
    // error must not be "reported on a screen the user left" — this is the screen they arrive at.
    error: UiMessage?,
    onOpenPeer: (String) -> Unit,
    onEndLink: () -> Unit,
    // What the last step wants the user to do next (after an NFC pairing: how its sync starts).
    notice: UiMessage? = null,
    busy: Boolean = false,
    onForgetPeer: (Peer) -> Unit = {},
    // The wall clock a row's long-unseen caption is judged against, in epoch seconds: the phone's, a test's own.
    nowSeconds: () -> Long = ::wallClockSeconds,
) {
    // A row's swiped Delete leads to the detail screen's forget, behind the same question: it drops the pinned key,
    // every grant and the replay floor, and a re-pairing needs the desktop again.
    var forgetting by remember { mutableStateOf<Peer?>(null) }
    // No pairing starts here: a desktop's card is the only way into one, and the Scan tab reads it.
    WorkspaceScaffold(title = stringResource(R.string.pairing_devices_title)) {
        if (error != null) HintCard(error.text(), tone = NoticeTone.Warning)
        if (notice != null) HintCard(notice.text())
        LiveDesktopLink(onEndLink)
        ThisDeviceCard(deviceFingerprint)
        Spacer(Modifier.height(Dimens.spaceXl))
        when (state) {
            // Each branch says something DIFFERENT about this device's authorization state, and the two that look
            // alike are the ones that must not be conflated: "no desktops are paired" is a claim, and making it while
            // the roster is unreadable would tell a user with paired desktops that nothing can reach their wallets.
            is PairingController.PeersState.Loading ->
                BodyText(stringResource(R.string.pairing_peers_loading))

            is PairingController.PeersState.Unavailable ->
                HintCard(
                    stringResource(R.string.pairing_peers_unavailable, state.reason.text()),
                    tone = NoticeTone.Warning,
                )

            is PairingController.PeersState.Loaded ->
                if (state.peers.isEmpty()) {
                    EmptyState(
                        stringResource(R.string.pairing_no_peers_title),
                        stringResource(R.string.pairing_no_peers_body),
                    )
                } else {
                    val now = nowSeconds()
                    state.peers.forEach { peer ->
                        PeerRow(
                            peer,
                            onClick = { onOpenPeer(peer.id) },
                            onDelete = { forgetting = peer },
                            nowSeconds = now,
                        )
                    }
                }
        }
    }
    forgetting?.let { peer ->
        AlertDialog(
            onDismissRequest = { forgetting = null },
            text = { BodyText(stringResource(R.string.pairing_forget_question, peer.name.ifBlank { peer.id })) },
            confirmButton = {
                TextButton(
                    onClick = { forgetting = null; onForgetPeer(peer) },
                    modifier = Modifier.dropObscuredTouches(),
                    enabled = !busy,
                ) {
                    Text(stringResource(R.string.pairing_forget_confirm), color = AirNoxTheme.colors.danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { forgetting = null }) {
                    Text(stringResource(R.string.pairing_forget_keep), color = AirNoxTheme.colors.textPrimary)
                }
            },
            containerColor = AirNoxTheme.colors.surface,
        )
    }
}

/** Why an edit may be refused, before it is tried, and the way out. Shown only while a desktop is connected. */
@Composable
private fun ColumnScope.LiveDesktopLink(onEndLink: () -> Unit) {
    val centralConnected by DeviceStatusHolder.centralConnectedState.collectAsState()
    if (!centralConnected) return
    HintCard(stringResource(A_DESKTOP_IS_CONNECTED))
    // NOT danger-toned, though it interrupts something. The only other red control on the detail screen is "Unpair
    // this device", which drops the pinned key, every grant and the replay floor; this ends a session the desktop can
    // open again in seconds.
    LowEmphasisButton(stringResource(END_THE_LINK), onEndLink, Modifier.align(Alignment.CenterHorizontally))
}

/** Why sharing and unpairing are refused while a desktop is on the link, and that it can be ended here. */
@StringRes
internal val A_DESKTOP_IS_CONNECTED: Int = R.string.pairing_desktop_connected

/** Ends the desktop's session with a goodbye; the phone stays findable and can be asked again. */
@StringRes
internal val END_THE_LINK: Int = R.string.pairing_end_the_link

/** The device's OWN SAP identity — the public a desktop pins at pairing; a desktop's id for this phone starts with
 * the same characters as its fingerprint. */
@Composable
private fun ThisDeviceCard(fingerprint: String?) {
    Text(
        stringResource(R.string.pairing_this_device),
        style = MaterialTheme.typography.labelSmall,
        color = AirNoxTheme.colors.textTertiary,
    )
    Spacer(Modifier.height(Dimens.spaceXs))
    if (fingerprint != null) {
        MonoText(
            text = stringResource(
                R.string.pairing_identity,
                ProtocolText.of(middleTruncate(fingerprint, head = 10, tail = 10)),
            ),
            style = MaterialTheme.typography.labelMedium,
        )
        BodyText(stringResource(R.string.pairing_identity_hint))
    } else {
        HintCard(stringResource(R.string.pairing_identity_unavailable), tone = NoticeTone.Warning)
    }
}

@Composable
fun BleAdvertiseScreen(
    controller: PairingController,
    onSasReady: () -> Unit,
    onCancel: () -> Unit,
    // How long the step stays findable with no desktop connected; a test passes less.
    windowMs: Long = PairingController.BLE_WINDOW_MS,
) {
    // THE PERMISSION IS THE FIRST GATE. Choosing Bluetooth lands here and asks for BLUETOOTH_ADVERTISE +
    // BLUETOOTH_CONNECT before anything else — the pairing session (and its identity check) opens only once
    // the permission is held, so a locked identity can never hide the prompt.
    BluetoothPermissionGate(R.string.pairing_discoverable_title, exit = R.string.pairing_cancel, onExit = onCancel) {
        // The radio has to be on first: a pairing opened with Bluetooth off has no advertiser for its whole life, so
        // the step offers "Enable Bluetooth" and opens the pairing once the radio is on.
        val gate = rememberBluetoothOffGate()
        val radioOff = BluetoothOffRule.offersEnable(gate.readiness)
        LaunchedEffect(radioOff) { if (radioOff) controller.onBluetoothOff() }
        BluetoothOffGate(
            gate,
            offer = { enableButton ->
                DiscoverableScaffold(onCancel) {
                    HintCard(ScanDesktopController.BLE_OFF.text(), tone = NoticeTone.Warning)
                    enableButton()
                }
            },
        ) { BleAdvertiseStep(controller, onSasReady, onCancel, windowMs) }
    }
}

/** The advertise step itself, once the permission is held and the radio is on. */
@Composable
private fun BleAdvertiseStep(
    controller: PairingController,
    onSasReady: () -> Unit,
    onCancel: () -> Unit,
    windowMs: Long,
) {
    LaunchedEffect(Unit) { controller.startBleSession() }
    // FINDABLE ONLY WHILE IN FRONT: leaving the app ends the window, as the card-free responder's does, so a pocketed
    // phone never pairs unattended.
    DisposableEffect(controller) {
        val stopListening = AppPresence.listen { inFront -> if (!inFront) controller.standDownBle(BleWindowEnd.AWAY) }
        onDispose { stopListening() }
    }
    val ble = controller.ble
    // Advertise + observe the handshake once the session is open. The peripheral drives frames on the DRIVE THREAD
    // (phone health F), so the tick only POSTS a read and the answer comes back as state — this loop reads
    // [BlePairingController.settled] rather than a return value.
    LaunchedEffect(ble) {
        if (ble == null) return@LaunchedEffect
        ble.start()
        // Counted in ticks, so the window runs on the composition's clock; a desktop on the link holds it open (the
        // peripheral's own setup deadline bounds that).
        var waitedMs = 0L
        while (!ble.settled) {
            if (waitedMs >= windowMs && !ble.centralConnected) {
                controller.standDownBle(BleWindowEnd.TIMED_OUT)
                return@LaunchedEffect
            }
            ble.tick()
            delay(BLE_TICK_MS)
            waitedMs += BLE_TICK_MS
        }
        if (ble.sasReady) onSasReady()
    }
    DiscoverableScaffold(onCancel) {
        // Errors surface here, AFTER the permission: a locked identity / busy slot ([lastError]) or an
        // advertise failure / refused second central ([BlePairingController.lastError]).
        controller.lastError?.let { HintCard(it.text(), tone = NoticeTone.Warning) }
        ble?.lastError?.let { HintCard(it.text(), tone = NoticeTone.Warning) }
        // Confirmed, but the record did not land: the endpoint is kept for another try, and the step shows only the
        // failure above and this offer, since the phone is no longer findable.
        if (ble?.recordPending == true) {
            PrimaryButton(
                stringResource(R.string.pairing_retry_save),
                { controller.retrySave() },
                Modifier.dropObscuredTouches(),
                enabled = !controller.busy,
            )
        } else {
            // A REFUSAL is not a wait. With no controller and an error on screen nothing is being prepared
            // and nothing will start — a radar pulse and "Preparing…" under the refusal would be a lie.
            val refused = ble == null && controller.lastError != null
            // A FAILED handshake has already ended the window, so it is said in a warning card as on the QR step, and
            // the radar that would say the phone is still findable goes with it.
            val failure = ble?.failure
            if (!refused && failure == null) {
                Box(Modifier.fillMaxWidth().testTag(BLE_RADAR_TEST_TAG), contentAlignment = Alignment.Center) {
                    RadarPulse()
                }
            }
            if (failure != null) {
                bleFailureCardText(failure, ble?.lastError)?.let {
                    HintCard(stringResource(it), Modifier.testTag(BLE_FAILURE_TEST_TAG), tone = NoticeTone.Warning)
                }
            } else {
                val status = when {
                    refused -> R.string.pairing_ble_refused
                    ble == null -> R.string.pairing_ble_preparing
                    ble.centralConnected -> R.string.pairing_ble_connected
                    ble.advertising -> R.string.pairing_ble_advertising
                    else -> R.string.pairing_ble_starting
                }
                BodyText(stringResource(status))
            }
            HintCard(stringResource(R.string.pairing_ble_peripheral_hint))
        }
    }
}

/** The advertise step's frame — its title and its one way out — around the step and around the radio's offer alike. */
@Composable
private fun DiscoverableScaffold(onCancel: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    ScreenScaffold(
        title = stringResource(R.string.pairing_discoverable_title),
        onBack = onCancel,
        footer = {
            LowEmphasisButton(
                stringResource(R.string.pairing_cancel),
                onCancel,
                Modifier.align(Alignment.CenterHorizontally),
            )
        },
        content = content,
    )
}

/** The NFC pairing's wait: the phone goes on the desktop's reader, where the card answers that desktop with the
 * pairing bound to its scanned code. */
@Composable
fun NfcTapScreen(
    error: UiMessage?,
    repairName: String?,
    onCancel: () -> Unit,
    nfc: NfcReadiness = NfcReadiness.ON,
    onOpenNfcSettings: () -> Unit = {},
) {
    ScreenScaffold(
        title = stringResource(R.string.pairing_nfc_title),
        onBack = onCancel,
        footer = {
            LowEmphasisButton(
                stringResource(R.string.pairing_cancel),
                onCancel,
                Modifier.align(Alignment.CenterHorizontally),
            )
        },
    ) {
        error?.let { HintCard(it.text(), tone = NoticeTone.Warning) }
        when (nfc) {
            NfcReadiness.ABSENT -> HintCard(stringResource(R.string.scan_nfc_absent), tone = NoticeTone.Warning)
            NfcReadiness.OFF -> {
                HintCard(stringResource(R.string.scan_nfc_off), tone = NoticeTone.Warning)
                PrimaryButton(stringResource(R.string.scan_open_nfc_settings), onOpenNfcSettings)
            }
            NfcReadiness.ON -> Unit
        }
        repairName?.let { HintCard(stringResource(R.string.pairing_nfc_repair_hint, it)) }
        // Stood down, the card is disarmed: a phone laid on the reader would get nothing, so the step stops asking.
        val armed = error != PairingController.NFC_STOPPED_TIMED_OUT
        if (nfc != NfcReadiness.ABSENT && armed) HintCard(stringResource(R.string.pairing_nfc_hint))
    }
}

/** The advertise screen's observation cadence. Internal so a test that stops the clock moves it by one tick. */
internal const val BLE_TICK_MS = 100L

/** How a test finds the advertise step's radar, which has no words to find it by. */
internal const val BLE_RADAR_TEST_TAG = "ble_radar"

/** How a test finds the advertise step's failure card, as distinct from its other cards. */
internal const val BLE_FAILURE_TEST_TAG = "ble_failure"

/** The REAL QR pairing: the responder's two turns over [QrPairingController]. */
@Composable
fun QrPairingScreen(qr: QrPairingController, onSasReady: () -> Unit, onCancel: () -> Unit) {
    var scanStats by remember { mutableStateOf(QrScanStats()) }
    val scanned = remember { Channel<QrScanStats>(Channel.CONFLATED) }
    LaunchedEffect(qr) { for (st in scanned) scanStats = st }
    // The frame time is the user's setting (Settings → SCANNING, the session responder reads the same one),
    // re-read before every pause, so a change made during the pairing takes the next frame.
    val frameMs by rememberUpdatedState(rememberQrFrameMs())
    // The tick loop: one choreography step per display frame until the SAS is ready, the handshake failed, or the
    // pairing was closed under the screen. Keyed on the controller so a new pairing gets a new loop; cancelled with
    // the composition.
    LaunchedEffect(qr) {
        opticalTickLoop(frameMs = { frameMs }) {
            if (qr.tick()) {
                onSasReady()
                true
            } else {
                qr.failure != null || qr.stalled || qr.closedUnder
            }
        }
    }
    val failure = qr.failure
    val ended = failure != null || qr.closedUnder
    ScreenScaffold(
        title = stringResource(R.string.pairing_qr_title),
        stepLabel = if (qr.turn == QrPairingController.Turn.SCAN) 1 to 3 else 2 to 3,
        onBack = onCancel,
        footer = {
            if (!ended && qr.turn == QrPairingController.Turn.SHOW) {
                PrimaryButton(stringResource(R.string.pairing_qr_flip_to_scan), { qr.flipToScan() })
                Spacer(Modifier.height(Dimens.spaceM))
            }
            LowEmphasisButton(
                stringResource(R.string.pairing_cancel),
                onCancel,
                Modifier.align(Alignment.CenterHorizontally),
            )
        },
    ) {
        when {
            ended -> {
                // A failed handshake says how it failed; a pairing closed under the screen (a lock) says only that
                // it did not complete.
                HintCard(
                    stringResource(failure?.let { pairingFailureText(it) } ?: R.string.pairing_failed_other),
                    tone = NoticeTone.Warning,
                )
                BodyText(stringResource(R.string.pairing_qr_restart))
            }

            qr.turn == QrPairingController.Turn.SCAN -> {
                HintCard(
                    stringResource(
                        if (qr.phase == SapPairingSession.Phase.AWAITING_INIT) {
                            R.string.pairing_qr_step1
                        } else {
                            R.string.pairing_qr_step3
                        },
                    ),
                )
                CameraPermissionGate {
                    QrCameraScanner(
                        onFrame = { frame -> qr.ingest(frame) }, // analyzer thread; the link serialises natively
                        onStats = { st -> scanned.trySend(st) },
                        modifier = Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(Dimens.radiusCard)),
                    )
                }
                QrScanProgress(scanStats)
            }

            else -> {
                HintCard(stringResource(R.string.pairing_qr_step2))
                Box(
                    modifier = Modifier.fillMaxWidth().aspectRatio(1f).padding(vertical = Dimens.spaceM),
                    contentAlignment = Alignment.Center,
                ) {
                    val symbol = qr.symbol
                    if (symbol != null) {
                        QrSymbolImage(
                            symbol = symbol,
                            modifier = Modifier.fillMaxWidth().aspectRatio(1f),
                            backing = rememberQrBacking(),
                        )
                    } else {
                        QrPlaceholder()
                    }
                }
                // The desktop's webcam is reading this screen now: the brightness that makes it readable is chosen here.
                QrBackingRow()
            }
        }
    }
}

/** User-facing wording for a handshake that failed on its own. A detected MITM is named as such, never
 *  flattened into a generic failure — the protocol caught an attacker on the wire and the user must hear it. */
@StringRes
private fun pairingFailureText(outcome: SapPairingDriver.Outcome): Int = when (outcome) {
    SapPairingDriver.Outcome.MitmDetected -> R.string.pairing_failed_mitm
    SapPairingDriver.Outcome.Malformed -> R.string.pairing_failed_malformed
    SapPairingDriver.Outcome.CardMismatch -> R.string.pairing_failed_card
    else -> R.string.pairing_failed_other
}

/** The advertise step's line for a handshake that failed: a detected MITM is named, as on every other pairing
 *  surface, and says not to retry on this link; any other failure reads the generic line. Every outcome is listed,
 *  with no `else`, so a new one (a new detected attack among them) cannot fall to the retry line unseen. */
@StringRes
internal fun bleFailureText(outcome: SapPairingDriver.Outcome): Int = when (outcome) {
    SapPairingDriver.Outcome.MitmDetected -> R.string.pairing_outcome_mitm
    SapPairingDriver.Outcome.RejectedByUser,
    SapPairingDriver.Outcome.Malformed,
    SapPairingDriver.Outcome.CardMismatch,
    SapPairingDriver.Outcome.NotAtCompareStep,
    SapPairingDriver.Outcome.NotConfirmed,
    is SapPairingDriver.Outcome.Paired,
    -> R.string.pairing_ble_failed
}

/** The advertise step's failure card, or null for none. An earlier error on the screen never hides a later
 * failure. */
@StringRes
internal fun bleFailureCardText(failure: SapPairingDriver.Outcome, lastError: UiMessage?): Int? =
    if (failure == SapPairingDriver.Outcome.NotConfirmed &&
        lastError == UiMessage.of(R.string.pairing_no_sas_readable)
    ) {
        null
    } else {
        bleFailureText(failure)
    }

/** SHOULD BE UNREACHABLE: the QR step with no live turn machine behind it. The flow reaches the step only from an
 * arrival that opened one, and the compare step's back pops past it, so this is the fail-loud form of "the pairing
 * could not be opened" rather than a blank screen that films nothing and says so to nobody. */
@Composable
fun QrPairingUnavailableScreen(onCancel: () -> Unit) {
    ScreenScaffold(
        title = stringResource(R.string.pairing_qr_title),
        onBack = onCancel,
        footer = {
            LowEmphasisButton(
                stringResource(R.string.pairing_cancel),
                onCancel,
                Modifier.align(Alignment.CenterHorizontally),
            )
        },
    ) {
        HintCard(stringResource(R.string.pairing_qr_unavailable), tone = NoticeTone.Danger)
    }
}

@Composable
fun SasCompareScreen(
    sas: String,
    onConfirm: (String) -> Unit,
    onReject: () -> Unit,
    defaultPeerName: String = stringResource(R.string.pairing_default_peer_name),
    busy: Boolean = false,
    // Why the last confirm did not land (it timed out, the app locked); null when nothing failed.
    error: UiMessage? = null,
    // The codes were confirmed but the record did not land: the primary button saves again, the other one cancels.
    recordPending: Boolean = false,
    onRetrySave: (String) -> Unit = {},
) {
    var name by remember { mutableStateOf(defaultPeerName) }
    ScreenScaffold(
        title = stringResource(R.string.pairing_sas_title),
        footer = {
            if (recordPending) {
                PrimaryButton(
                    stringResource(R.string.pairing_retry_save),
                    { onRetrySave(name) },
                    Modifier.dropObscuredTouches(),
                    enabled = !busy,
                )
            } else {
                PrimaryButton(
                    stringResource(R.string.pairing_sas_match),
                    { onConfirm(name) },
                    Modifier.dropObscuredTouches(),
                    enabled = !busy && name.isNotBlank(),
                )
            }
            Spacer(Modifier.height(Dimens.spaceM))
            LowEmphasisButton(
                stringResource(if (recordPending) R.string.pairing_cancel else R.string.pairing_sas_mismatch),
                onReject,
                Modifier.align(Alignment.CenterHorizontally),
                danger = !recordPending, enabled = !busy,
            )
        },
    ) {
        if (error != null) HintCard(error.text(), tone = NoticeTone.Warning)
        BodyText(stringResource(R.string.pairing_sas_hint))
        Box(Modifier.fillMaxWidth().height(Dimens.spaceM))
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { SasBlock(sas) }
        Spacer(Modifier.height(Dimens.spaceXl))
        // The name is the LOCAL user's label: nothing on the wire carries one, and a name the desktop
        // could choose is a name it could use to impersonate another entry in this list.
        LabeledTextField(
            value = name,
            onValueChange = { name = it },
            label = stringResource(R.string.pairing_sas_name_field),
        )
    }
}

/** The grant that follows a pairing. A pairing grants nothing by itself, so without this step the desktop's next
 * sync would find no wallet. */
@Composable
fun GrantAfterPairingScreen(
    peerName: String,
    wallets: List<WalletSummary>,
    selected: List<String>,
    busy: Boolean,
    error: UiMessage?,
    onToggle: (String) -> Unit,
    onShareAndSync: () -> Unit,
    onSkip: () -> Unit,
    notice: UiMessage? = null,
    replaceCandidates: List<Peer> = emptyList(),
    onReplace: (Peer) -> Unit = {},
    onKeepAll: () -> Unit = {},
) {
    var replacing by remember { mutableStateOf<Peer?>(null) }
    ScreenScaffold(
        title = stringResource(R.string.pairing_grant_title),
        help = HelpTopic.WALLET_SHARING,
        footer = {
            PrimaryButton(
                text = stringResource(
                    if (selected.isEmpty()) {
                        R.string.pairing_grant_share_nothing
                    } else {
                        R.string.pairing_grant_share_and_sync
                    },
                ),
                onClick = if (selected.isEmpty()) onSkip else onShareAndSync,
                modifier = Modifier.dropObscuredTouches(),
                enabled = !busy,
            )
            // Cancel ends the choice as "share nothing": the desktop's next tap gets no wallet.
            LowEmphasisButton(
                stringResource(R.string.pairing_cancel),
                onSkip,
                Modifier.align(Alignment.CenterHorizontally),
                enabled = !busy,
            )
        },
    ) {
        error?.let { HintCard(it.text(), tone = NoticeTone.Danger) }
        notice?.let { HintCard(it.text()) }
        HintCard(stringResource(R.string.pairing_grant_paired_sees_nothing, peerName))
        BodyText(stringResource(R.string.pairing_grant_hint))
        if (wallets.isEmpty()) {
            EmptyState(
                stringResource(R.string.pairing_grant_no_wallets_title),
                stringResource(R.string.pairing_grant_no_wallets_body),
            )
        } else {
            SectionCaption(stringResource(R.string.pairing_grant_wallets_caption))
            wallets.forEach { w ->
                WalletAclRow(
                    wallet = w,
                    checked = selected.contains(w.id),
                    onToggle = { onToggle(w.id) },
                    enabled = !busy,
                )
            }
        }
        if (replaceCandidates.isNotEmpty()) {
            SectionCaption(stringResource(R.string.pairing_replace_caption))
            BodyText(stringResource(R.string.pairing_replace_hint))
            // A candidate's tap leads to the unpair question, not to its details: labelled so, with no chevron.
            val unpairLabel = stringResource(R.string.pairing_peer_delete)
            replaceCandidates.forEach { peer ->
                PeerRow(
                    peer,
                    onClick = { if (!busy) replacing = peer },
                    onClickLabel = unpairLabel,
                    chevron = false,
                )
            }
            LowEmphasisButton(
                stringResource(R.string.pairing_replace_keep_all),
                onKeepAll,
                Modifier.align(Alignment.CenterHorizontally),
                enabled = !busy,
            )
        }
    }
    replacing?.let { peer ->
        AlertDialog(
            onDismissRequest = { replacing = null },
            text = { BodyText(stringResource(R.string.pairing_forget_question, peer.name.ifBlank { peer.id })) },
            confirmButton = {
                TextButton(
                    onClick = { replacing = null; onReplace(peer) },
                    modifier = Modifier.dropObscuredTouches(),
                    enabled = !busy,
                ) {
                    Text(stringResource(R.string.pairing_forget_confirm), color = AirNoxTheme.colors.danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { replacing = null }) {
                    Text(stringResource(R.string.pairing_forget_keep), color = AirNoxTheme.colors.textPrimary)
                }
            },
            containerColor = AirNoxTheme.colors.surface,
        )
    }
}

/** A pairing that LANDED. */
@Composable
fun PairingDoneScreen(peerName: String, onDone: () -> Unit) {
    ScreenScaffold(
        title = stringResource(R.string.pairing_done_title),
        footer = { PrimaryButton(stringResource(R.string.pairing_done), onDone) },
    ) {
        HintCard(stringResource(R.string.pairing_done_recorded, peerName))
        HintCard(stringResource(R.string.pairing_done_no_access))
    }
}

@Composable
fun PeerDetailScreen(
    peer: Peer,
    wallets: List<WalletSummary>,
    busy: Boolean,
    error: UiMessage?,
    notice: UiMessage?,
    onToggleBinding: (String) -> Unit,
    onSetProAllowed: (Boolean) -> Unit,
    onUnpair: () -> Unit,
    onEndLink: () -> Unit,
    onBack: () -> Unit,
) {
    // Forgetting a desktop is DURABLE and irreversible: it drops the pinned key, every wallet grant and the
    // replay floor, and re-pairing needs a fresh SAS comparison on both screens. One mis-tap on a screen the
    // user opened only to look must not do that.
    var confirming by remember(peer.id) { mutableStateOf(false) }
    WorkspaceScaffold(
        title = peer.name,
        onBack = onBack,
        footer = {
            if (confirming) {
                BodyText(stringResource(R.string.pairing_forget_question, peer.name.ifBlank { peer.id }))
                Spacer(Modifier.height(Dimens.spaceM))
                PrimaryButton(
                    stringResource(R.string.pairing_forget_confirm),
                    onUnpair,
                    Modifier.dropObscuredTouches(),
                    enabled = !busy,
                )
                Spacer(Modifier.height(Dimens.spaceM))
                LowEmphasisButton(
                    stringResource(R.string.pairing_forget_keep),
                    { confirming = false },
                    Modifier.align(Alignment.CenterHorizontally),
                )
            } else {
                LowEmphasisButton(
                    stringResource(R.string.pairing_unpair),
                    { confirming = true },
                    Modifier.align(Alignment.CenterHorizontally),
                    danger = true,
                )
            }
        },
    ) {
        MonoText(
            text = stringResource(
                R.string.pairing_fingerprint,
                ProtocolText.of(middleTruncate(peer.id, head = 10, tail = 10)),
            ),
            color = AirNoxTheme.colors.textTertiary,
            style = MaterialTheme.typography.labelMedium,
        )
        // ABOVE the controls it explains, not beside them: every toggle below and the unpair in the footer
        // are refused while this is showing, and a user who reads the reason after the refusal has already
        // been told the write failed for no reason they can see.
        LiveDesktopLink(onEndLink)

        Text(
            stringResource(R.string.pairing_shared_wallets),
            style = MaterialTheme.typography.labelSmall,
            color = AirNoxTheme.colors.textTertiary,
        )
        HintCard(stringResource(R.string.pairing_shared_wallets_hint))
        // Count the grants of wallets this device does not list too: no row would show them.
        val unknownGrants = peer.boundWallets - wallets.map { it.id }.toSet()
        wallets.forEach { wallet ->
            // Every toggle is a durable roster write followed by a re-read — the screen never holds an
            // edit the disk does not. `busy` blocks a second tap from racing the write in flight.
            WalletAclRow(
                wallet = wallet,
                checked = peer.boundWallets.contains(wallet.id),
                enabled = !busy,
                onToggle = { onToggleBinding(wallet.id) },
            )
        }

        if (unknownGrants.isNotEmpty()) {
            HintCard(
                pluralStringResource(R.plurals.pairing_unknown_grants, unknownGrants.size, unknownGrants.size),
                tone = NoticeTone.Warning,
            )
        }

        // What the tick or untick just written will do — under the rows it is about. The phone never contacts a
        // desktop, so the change travels at that desktop's next connection, and the line says exactly that.
        notice?.let { HintCard(it.text()) }

        Text(
            stringResource(R.string.pairing_pro_caption),
            style = MaterialTheme.typography.labelSmall,
            color = AirNoxTheme.colors.textTertiary,
        )
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.pairing_pro_toggle),
                style = MaterialTheme.typography.bodyLarge,
                color = AirNoxTheme.colors.textPrimary,
                modifier = Modifier.weight(1f),
            )
            Checkbox(
                checked = peer.proAllowed,
                enabled = !busy,
                onCheckedChange = { onSetProAllowed(it) },
                modifier = Modifier.dropObscuredTouches(),
            )
        }
        error?.let { HintCard(stringResource(R.string.pairing_could_not_save, it.text())) }
        HintCard(stringResource(R.string.pairing_pro_hint))
    }
}
