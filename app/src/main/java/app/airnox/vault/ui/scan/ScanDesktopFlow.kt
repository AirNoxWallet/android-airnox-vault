package app.airnox.vault.ui.scan

import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.airnox.vault.transport.nfcReadiness
import app.airnox.vault.transport.nfcReadinessUpdates
import androidx.compose.runtime.collectAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.airnox.vault.transport.HostCardUri
import app.airnox.vault.R
import app.airnox.vault.ui.components.text
import app.airnox.vault.device.DeviceCoordinatorHolder
import app.airnox.vault.device.SessionParams
import app.airnox.vault.ui.pairing.LocalRadioProbe
import app.airnox.vault.transport.SapQrCodec
import app.airnox.vault.ui.camera.CameraPermissionGate
import app.airnox.vault.ui.camera.QrCameraScanner
import app.airnox.vault.ui.components.HintCard
import app.airnox.vault.ui.components.LowEmphasisButton
import app.airnox.vault.ui.components.NoticeTone
import app.airnox.vault.ui.components.PrimaryButton
import app.airnox.vault.ui.components.QrBackingRow
import app.airnox.vault.ui.components.QrSymbolImage
import app.airnox.vault.ui.shell.WorkspaceScaffold
import app.airnox.vault.ui.components.rememberQrBacking
import app.airnox.vault.ui.pairing.BluetoothOffGate
import app.airnox.vault.ui.pairing.BluetoothOffRule
import app.airnox.vault.ui.pairing.rememberBluetoothOffGate
import kotlinx.coroutines.channels.Channel
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import app.airnox.vault.ui.theme.Dimens
import app.airnox.vault.wallet.ContactCode
import app.airnox.vault.wallet.DeviceContactFamilies
import app.airnox.vault.wallet.ScannedContact
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The UNIVERSAL "Scan desktop" entry: point the camera at what the desktop shows first, its host card, and this
 * device answers with the hello and routes itself, with no Pair-vs-Sync choice and no device picker. */
@Composable
fun ScanDesktopFlow(
    // Whether this screen holds the device's link, reported per stage ([Stage.ownsTheLink]); the host stands the
    // card-free responder down while it is true.
    onLinkOpen: (Boolean) -> Unit = {},
    onSyncWith: (staticHex: String, card: HostCardUri.HostCard?) -> Unit,
    onPairNew: (card: HostCardUri.HostCard?) -> Unit,
    // The BLE routes: the flow routes out the moment the decision lands. They have no defaults on purpose, so a
    // caller cannot forget them and send a BLE-only card down the QR route.
    onSyncWithBle: (staticHex: String, sessionUuid: String, pairUuid: String, card: HostCardUri.HostCard?) -> Unit,
    onPairNewBle: (pairUuid: String, card: HostCardUri.HostCard?) -> Unit,
    // The NFC route: every NFC card goes to the NFC pairing bound to it; a paired desktop's is paired again.
    onPairNewNfc: (card: HostCardUri.HostCard) -> Unit,
    // A contact's code was read (the desktop's hand-over code, or a payment code): the address book opens on it.
    onContact: (ScannedContact) -> Unit = {},
    // Where a shown hello waits out a tab switch: the host's, so coming back shows the same answer.
    hold: ScanAnswerHold = remember { ScanAnswerHold() },
    // THE CAMERA, AS A SLOT.
    scanner: @Composable (onFrame: (ByteArray) -> Unit, onText: (String) -> Unit) -> Unit =
        { onFrame, onText ->
            CameraPermissionGate {
                QrCameraScanner(
                    // No live link here: a frame routes nowhere, it only says that something decoded that was
                    // not the card, and whether it was a desktop's protocol frame ([ScanDesktopController.sawRawSymbol]).
                    onFrame = { frame -> onFrame(frame) },
                    onText = onText,
                    // Only a protocol frame is a frame here: an address spelled in the frame alphabets is text.
                    isFrame = SapQrCodec::isSapFrame,
                    modifier = Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(Dimens.radiusCard)),
                )
            }
        },
) {
    val appContext = LocalContext.current.applicationContext
    val radioProbe = LocalRadioProbe.current
    val controller = remember {
        ScanDesktopController(
            peers = { DeviceCoordinatorHolder.pairedPeers() },
            ownStaticPub = { DeviceCoordinatorHolder.identityPublic() },
            bleReadiness = { radioProbe(appContext) },
            nfcReadiness = { appContext.nfcReadiness() },
            hold = hold,
            isSapFrame = SapQrCodec::isSapFrame,
            contactOf = ::scannedContactOf,
        )
    }
    // Camera text arrives on the analyzer's thread; the channel marshals it into this composition's coroutine, where
    // the controller's Compose state may be written.
    val texts = remember { Channel<String>(Channel.CONFLATED) }
    LaunchedEffect(Unit) { for (text in texts) controller.accept(text, onContact) }
    // A symbol that came back as raw bytes rather than text arrives the same way: this screen has no link, so its
    // bytes are only checked for a protocol frame. Conflating loses nothing, as the camera reads it again.
    val rawSymbols = remember { Channel<ByteArray>(Channel.CONFLATED) }
    LaunchedEffect(Unit) { for (bytes in rawSymbols) controller.sawRawSymbol(bytes) }

    // A BOTTOM-BAR TAB ROOT while it is scanning, so back falls through to the system there. Past that,
    // back means "that was the wrong code" and returns the camera rather than leaving the tab.
    BackHandler(enabled = controller.stage !is ScanDesktopController.Stage.Scanning) { controller.reset() }

    val linkOpen = controller.stage.ownsTheLink()
    LaunchedEffect(linkOpen) { onLinkOpen(linkOpen) }
    // Cleared on the way out however the screen leaves — a tab switch and the lock gate both dispose it —
    // because a held report would outlive the answer it described and keep the phone unfindable.
    DisposableEffect(Unit) { onDispose { onLinkOpen(false) } }

    WorkspaceScaffold(title = stringResource(R.string.scan_title)) {
        when (val stage = controller.stage) {
            ScanDesktopController.Stage.Scanning -> {
                HintCard(stringResource(R.string.scan_aim))
                scanner(
                    { bytes -> rawSymbols.trySend(bytes) },
                    { text -> texts.trySend(text) },
                )
                // Under the preview, where the user is already looking, and only while it is true.
                controller.scanNotice?.let { notice -> HintCard(notice.text(), tone = NoticeTone.Warning) }
            }

            is ScanDesktopController.Stage.Showing -> {
                // Worded as ROUTING, not as presence: the card is replayable plaintext, so "the scanned
                // code names X" is all it proves — never "X is the machine in front of you". (Trust is
                // unchanged either way: a misrouted answer fails closed downstream.)
                if (stage.knownHex != null) {
                    HintCard(stringResource(R.string.scan_known_desktop, stage.knownName.orEmpty()))
                } else {
                    HintCard(stringResource(R.string.scan_unknown_desktop))
                }
                // Rendered per URI, not per recomposition: the symbol is pure function of the text.
                val symbol = remember(stage.helloUri) {
                    SapQrCodec.encodeText(stage.helloUri, SessionParams.QR_ECC)
                }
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
                // The desktop's camera is looking at this panel right now, so the brightness that makes it
                // readable is decided here rather than in a settings screen the user would have to leave
                // the transfer to reach.
                QrBackingRow()
                PrimaryButton(
                    stringResource(
                        if (stage.knownHex != null) {
                            R.string.scan_continue_to_sync
                        } else {
                            R.string.scan_continue_to_pairing
                        },
                    ),
                    { controller.continueRoute(onSyncWith, onPairNew) },
                )
                Box(Modifier.height(Dimens.spaceM).fillMaxWidth())
                LowEmphasisButton(
                    stringResource(R.string.scan_again),
                    { controller.reset() },
                    Modifier.align(Alignment.CenterHorizontally),
                )
            }

            is ScanDesktopController.Stage.BleRouting -> {
                // Nothing to show and nothing to tap: the answer is the advertisement the routed-to screen starts.
                HintCard(
                    if (stage.knownHex != null) {
                        stringResource(R.string.scan_ble_known, stage.knownName.orEmpty())
                    } else {
                        stringResource(R.string.scan_ble_unknown)
                    },
                )
                LaunchedEffect(stage) {
                    controller.continueBleRoute(onSyncWithBle, onPairNewBle)
                }
            }

            is ScanDesktopController.Stage.NfcRouting -> {
                HintCard(
                    if (stage.knownHex != null) {
                        stringResource(R.string.scan_nfc_known, stage.knownName.orEmpty())
                    } else {
                        stringResource(R.string.scan_nfc_unknown)
                    },
                )
                LaunchedEffect(stage) { controller.continueNfcRoute(onPairNewNfc) }
            }

            is ScanDesktopController.Stage.Failed -> {
                HintCard(stage.message.text(), tone = NoticeTone.Warning)
                PrimaryButton(stringResource(R.string.scan_again), { controller.reset() })
            }

            is ScanDesktopController.Stage.BluetoothOff -> {
                // A Bluetooth-only card with the radio off: "Enable Bluetooth" instead of "Scan again", which would
                // land right here.
                HintCard(stage.message.text(), tone = NoticeTone.Warning)
                val gate = rememberBluetoothOffGate()
                // The moment the gate reads the radio as anything but off, the KEPT card is answered again — keyed
                // on both, so each re-check that moves the answer is acted on once.
                LaunchedEffect(stage, gate.readiness) {
                    if (!BluetoothOffRule.offersEnable(gate.readiness)) controller.bluetoothReturned()
                }
                BluetoothOffGate(gate) {
                    PrimaryButton(stringResource(R.string.scan_again), { controller.reset() })
                }
            }

            is ScanDesktopController.Stage.NfcOff -> {
                // An NFC-only card with NFC off: the refusal line and the system's NFC settings. Every NFC switch,
                // the shade's tile included, and every return to this screen reads NFC again, and answers the KEPT
                // card once it is on.
                HintCard(stage.message.text(), tone = NoticeTone.Warning)
                val context = LocalContext.current
                val nfcNow by remember(context) { context.nfcReadinessUpdates() }.collectAsState(initial = null)
                var resumes by remember(stage) { mutableIntStateOf(0) }
                LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { resumes++ }
                LaunchedEffect(stage, resumes, nfcNow) { controller.nfcReturned() }
                PrimaryButton(stringResource(R.string.scan_open_nfc_settings), {
                    try {
                        context.startActivity(Intent(Settings.ACTION_NFC_SETTINGS))
                    } catch (_: ActivityNotFoundException) {
                        // No such page on this build: NFC stays reachable from the system's own settings.
                    }
                })
                Box(Modifier.height(Dimens.spaceM).fillMaxWidth())
                LowEmphasisButton(
                    stringResource(R.string.scan_again),
                    { controller.reset() },
                    Modifier.align(Alignment.CenterHorizontally),
                )
            }
        }
    }
}

// The contact a scanned text proposes: the code's parser, then the core's family check off the main thread. A text
// whose address no family reads proposes none.
private suspend fun scannedContactOf(text: String): ScannedContact? {
    val contact = ContactCode.parse(text) ?: return null
    return withContext(Dispatchers.Default) {
        contact.takeIf { DeviceContactFamilies.chainKeyOf(it.address) != null }
    }
}
