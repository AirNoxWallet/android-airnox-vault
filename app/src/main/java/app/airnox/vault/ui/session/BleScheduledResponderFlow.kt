package app.airnox.vault.ui.session

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import app.airnox.vault.R
import app.airnox.vault.text.UiMessage
import app.airnox.vault.ui.components.text
import app.airnox.vault.device.DeviceCoordinatorHolder
import app.airnox.vault.device.SessionParams
import app.airnox.vault.device.SessionPeerChoice
import app.airnox.vault.device.StallPhase
import app.airnox.vault.device.StaticHex
import app.airnox.vault.transport.BlindHintKey
import app.airnox.vault.transport.ScheduledRendezvous
import app.airnox.vault.ui.components.BodyText
import app.airnox.vault.ui.components.HintCard
import app.airnox.vault.ui.components.LowEmphasisButton
import app.airnox.vault.ui.components.NoticeTone
import app.airnox.vault.ui.components.ScreenScaffold
import app.airnox.vault.wallet.VaultSession
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/** The BLE session responder without a card. One paired desktop is pinned at once; with several, the responder
 * waits until the calling one names itself. A new desktop still needs a card. */
@Composable
fun BleScheduledResponderFlow(
    onExit: () -> Unit,
    // WHETHER THIS IS ON SCREEN. The host decides, from [ResponderArming].
    visible: Boolean = true,
    // The device is WAITING on a person, and this screen is not the one showing. The host brings it forward;
    // see [ResponderArming.comesForward] for why only a question qualifies.
    onDeviceIsAsking: (Boolean) -> Unit = {},
    // Just after "Share and sync": a desktop on the link starts the sync ([onSyncStarted]), and none connecting within
    // [StallPhase.SYNC_AFTER_GRANT] sends the screen away ([onSyncNotStarted]) while the responder stays armed.
    syncAfterGrant: Boolean = false,
    onSyncStarted: () -> Unit = {},
    onSyncNotStarted: () -> Unit = {},
    // The last session's ending above the wait, the host's to keep across a lock ([BleSessionRunning]'s own).
    @StringRes keptEnding: Int? = null,
    onEnded: (Int) -> Unit = {},
    onOpened: () -> Unit = {},
    // TEST-ONLY: every controller the running session builds, handed through to [BleSessionRunning]'s own seam.
    onControllerForTest: (BleSessionResponderController) -> Unit = {},
) {
    var error by remember { mutableStateOf<UiMessage?>(null) }
    var desktopHex by remember { mutableStateOf<String?>(null) }
    var ownStaticHex by remember { mutableStateOf<String?>(null) }
    // The desktops a routing hint may name, when this phone is paired with more than one.
    var candidatesHex by remember { mutableStateOf<List<String>>(emptyList()) }

    // Only while this screen is the one the user is looking at: an armed-but-unseen responder that swallowed
    // Back would break every other screen in the app.
    BackHandler(enabled = visible) { onExit() }

    // The roster, read again whenever it changes. A change that lands while a desktop is on the link waits until that
    // is over: a roster edit never tears down a live session.
    val rosterVersion by DeviceCoordinatorHolder.rosterVersionState.collectAsState()
    // Above the early return below, because the re-read waits on it; the running session reports it.
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(busy) { if (busy) onSyncStarted() }
    LaunchedEffect(rosterVersion, busy) {
        if (busy) return@LaunchedEffect
        // Every way this read fails takes the desktops away with it: a responder never outlives the roster that
        // justified it, and its dispose clears the workspace status.
        fun refuse(message: UiMessage) {
            error = message
            desktopHex = null
            candidatesHex = emptyList()
        }
        if (VaultSession.appPassword == null) { refuse(SessionParams.LOCKED); return@LaunchedEffect }
        // A cancelled read (the keys changed while it waited) is not a failed one: it refuses nothing, so the
        // responder a new session has just started is not torn down under it.
        val peers = runCatching { DeviceCoordinatorHolder.pairedPeers() }.getOrElse {
            if (it is CancellationException) throw it
            refuse(UiMessage.ofRefusal(it, R.string.session_could_not_read_desktops))
            return@LaunchedEffect
        }
        // With several desktops the session waits, unpinned, until the calling one names itself as one of these
        // candidates.
        var pinned: ByteArray? = null
        var waitFor: List<ByteArray> = emptyList()
        when (val choice = SessionPeerChoice.resolve(peers)) {
            SessionPeerChoice.None -> { refuse(SessionParams.NOT_PAIRED); return@LaunchedEffect }
            SessionPeerChoice.Unknown -> { refuse(SessionParams.NOT_THIS_DESKTOP); return@LaunchedEffect }
            is SessionPeerChoice.Ambiguous -> waitFor = choice.peers.map { it.staticPub }
            is SessionPeerChoice.Single -> pinned = choice.peer.staticPub
        }
        val own = runCatching { DeviceCoordinatorHolder.identityPublic() }
            .onFailure { if (it is CancellationException) throw it }
            .getOrNull()
        if (own == null || own.size != SessionPeerChoice.STATIC_SIZE) {
            refuse(NO_IDENTITY_TO_ADVERTISE)
            return@LaunchedEffect
        }
        // Hex, not arrays: Compose compares remember keys by ==, which for a ByteArray is reference equality.
        ownStaticHex = StaticHex.encode(own)
        desktopHex = pinned?.let(StaticHex::encode)
        candidatesHex = waitFor.map(StaticHex::encode)
    }

    val hex = desktopHex
    val ownHex = ownStaticHex
    val candidates = candidatesHex
    if ((hex == null && candidates.isEmpty()) || ownHex == null) {
        // Nothing to advertise yet, and nothing to say about it to a user who is not here.
        if (!visible) return
        ScreenScaffold(
            title = stringResource(BleResponderScreen.CardFree.title),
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
            if (err != null) {
                HintCard(err.text(), tone = NoticeTone.Warning)
            } else {
                BodyText(stringResource(R.string.session_reading_desktops))
            }
        }
        return
    }

    val rendezvous = remember(ownHex) { ScheduledRendezvous(StaticHex.decode(ownHex)!!) }
    // Saved, because a session kept across a recreation may be on a bucket the clock has already left.
    var advertisedBucket by rememberSaveable(ownHex) { mutableStateOf(rendezvous.bucketAt(nowUnixSeconds())) }
    val serviceUuid = remember(rendezvous, advertisedBucket) { UUID.fromString(rendezvous.uuidFor(advertisedBucket)) }
    // A desktop names itself blind, under the bucket of the uuid it found: this one, which the session is keyed on.
    val blindHint = remember(ownHex, advertisedBucket) { BlindHintKey(StaticHex.decode(ownHex)!!, advertisedBucket) }

    // The clock, read coarsely. The decision — whether this bucket may roll — is the pure object's; this loop
    // only feeds it the two facts it needs and applies its answer.
    LaunchedEffect(rendezvous) {
        while (true) {
            delay(ScheduledRendezvous.ROLL_POLL_MS)
            val now = rendezvous.bucketAt(nowUnixSeconds())
            if (rendezvous.shouldRoll(advertisedBucket, now, busy)) advertisedBucket = now
        }
    }

    BleSessionRunning(
        hex,
        serviceUuid,
        onExit,
        candidateStaticsHex = candidates,
        blindHint = blindHint,
        onBusyChanged = { busy = it },
        screen = BleResponderScreen.CardFree,
        visible = visible,
        onDeviceIsAsking = onDeviceIsAsking,
        onStalled = { phase, _ -> if (phase == StallPhase.SYNC_AFTER_GRANT) onSyncNotStarted() },
        syncAfterGrant = syncAfterGrant,
        keptEnding = keptEnding,
        onEnded = onEnded,
        onOpened = onOpened,
        onControllerForTest = onControllerForTest,
    )
}

private fun nowUnixSeconds(): Long = System.currentTimeMillis() / 1_000L

/** No identity yet — nothing to derive the scheduled uuid from. */
internal val NO_IDENTITY_TO_ADVERTISE: UiMessage = UiMessage.of(R.string.session_identity_not_ready)
