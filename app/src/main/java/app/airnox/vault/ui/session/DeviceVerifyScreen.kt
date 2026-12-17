package app.airnox.vault.ui.session

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import app.airnox.vault.R
import app.airnox.vault.chain.HumanHashInput
import app.airnox.vault.text.ProtocolText
import app.airnox.vault.text.RequestText
import app.airnox.vault.text.UiMessage
import app.airnox.vault.ui.components.BodyText
import app.airnox.vault.ui.components.FieldRow
import app.airnox.vault.ui.components.HelpTopic
import app.airnox.vault.ui.components.HintCard
import app.airnox.vault.ui.components.LowEmphasisButton
import app.airnox.vault.ui.components.MonoAddress
import app.airnox.vault.ui.components.NoticeTone
import app.airnox.vault.ui.components.PrimaryButton
import app.airnox.vault.ui.components.ScreenScaffold
import app.airnox.vault.ui.components.ScreenSheet
import app.airnox.vault.ui.components.SectionCaption
import app.airnox.vault.ui.components.text
import kotlinx.coroutines.delay
import app.airnox.vault.ui.components.dropObscuredTouches

/** THE verify screen: a paired desktop asked this device to derive a receive address, and the user compares it
 * here with the one the desktop shows; nothing is answered until they say they looked (the desktop controls what
 * it sends and shows, so only the look HERE verifies). */
@Composable
fun DeviceVerifyScreen(
    request: DeviceVerifyRequest,
    onAcknowledge: () -> Unit,
    onAbandon: (VerifyExit) -> Unit,
    // The window and the clock as seams, the same shape and for the same reason as the confirm screen:
    // a test can set neither the platform's accessibility answer nor the device's clock.
    windowMs: Long? = null,
    nowMs: () -> Long = { SystemClock.elapsedRealtime() },
    // When the window starts, on [nowMs]'s clock: the moment a controller recorded the screen as opened (its own
    // deadline then matches). Null counts from the request's adoption, or this screen's first composition.
    startedAtMs: Long? = null,
    // What the link needs of the person meanwhile (over NFC: keep the phone on the reader); null for none.
    hint: UiMessage? = null,
) {
    // Keyed on the token so a NEW request re-arms the controls; within one request the first answer is the
    // only answer, so a tap landing in the same frame as the expiry is still one answer. Saved, so a recreation
    // of the activity does not offer the answer again over a look already confirmed.
    var answered by rememberSaveable(request.token) { mutableStateOf(false) }
    val answer = { relay: () -> Unit ->
        if (!answered) {
            answered = true
            relay()
        }
    }

    // A help sheet belongs to the screen it was opened over: one over whatever came before ends as this request takes
    // over, and one opened over this request ends with it.
    DisposableEffect(request.token) {
        ScreenSheet.end()
        onDispose { ScreenSheet.end() }
    }

    // The window belongs to the REQUEST: it starts when the device adopted it (a verification held behind a signature
    // is drawn late, its desktop already waiting) and is saved per token, so neither a recomposition nor a trip
    // behind another screen hands a fresh window to a request the desktop has already waited on.
    val platformWindowMs = rememberHeldRequestWindowMs()
    val totalMs = windowMs ?: platformWindowMs
    val windowStartMs = rememberSaveable(request.token) { startedAtMs ?: request.adoptedAtMs ?: nowMs() }
    var elapsedMs by remember(request.token) { mutableStateOf(nowMs() - windowStartMs) }
    // Through rememberUpdatedState because the LaunchedEffect captures its closure once for the life of
    // the token, unlike every other caller below, which rebuilds on each recomposition.
    val currentAbandon by rememberUpdatedState(onAbandon)
    val currentAnswer by rememberUpdatedState(answer)
    if (ConfirmDeadline.isBounded(totalMs)) {
        LaunchedEffect(request.token, totalMs) {
            while (true) {
                val elapsed = nowMs() - windowStartMs
                elapsedMs = elapsed
                if (ConfirmDeadline.expired(elapsed, totalMs)) break
                delay(ConfirmDeadline.TICK_MS)
            }
            currentAnswer { currentAbandon(VerifyExit.DEADLINE) }
        }
    }

    // Disabled once an answer is out rather than swallowed: a back press that does nothing is how a screen
    // whose abandon could not be relayed becomes one with no exit at all.
    BackHandler(enabled = !answered) { answer { onAbandon(VerifyExit.BACK) } }
    val acknowledgeLabel = stringResource(ACKNOWLEDGE_LABEL)
    val addressRole = stringResource(R.string.session_verify_address_role)
    ScreenScaffold(
        title = stringResource(R.string.session_verify_title),
        help = HelpTopic.VERIFY_ADDRESS,
        footer = {
            hint?.let { HintCard(it.text()) }
            DeadlineRow(elapsedMs, totalMs, answered, ConfirmDeadline.AUTO_CANCELS)
            PrimaryButton(
                acknowledgeLabel,
                { answer(onAcknowledge) },
                Modifier.dropObscuredTouches(),
                enabled = !answered,
            )
            LowEmphasisButton(
                stringResource(R.string.session_verify_cancel),
                { answer { onAbandon(VerifyExit.CANCEL) } },
                Modifier.align(Alignment.CenterHorizontally),
                enabled = !answered,
            )
        },
    ) {
        HintCard(stringResource(R.string.session_verify_hint), tone = NoticeTone.Warning)
        SectionCaption(stringResource(R.string.session_verify_caption))
        // The address block, with the address's hh picture, which the desktop draws for the same account: a
        // comparison at a glance beside the character-by-character one the hint asks for. The chain comes from
        // the URN the device parsed, never from the address string.
        MonoAddress(
            request.address,
            modifier = Modifier.semantics { contentDescription = addressRole },
            picture = remember(request.chainKey, request.address) {
                HumanHashInput.ofChainKey(request.chainKey, request.address)
            },
        )
        FieldRow(stringResource(R.string.session_network), request.chainTitle, mono = false)
        // TON: the contract the address above is derived under, when the request named one.
        if (request.walletVersion.isNotEmpty()) {
            FieldRow(
                stringResource(R.string.session_wallet_contract),
                RequestText.shown(request.contractLabel),
                mono = false,
            )
        }
        if (request.derivationPath.isNotEmpty()) {
            FieldRow(
                stringResource(R.string.session_path),
                stringResource(
                    R.string.session_path_value,
                    ProtocolText.of(RequestText.shown(request.derivationPath)),
                    RequestText.shown(request.derivationType),
                ),
                mono = true,
            )
        }
        // These came with the request, so each is escaped.
        FieldRow(stringResource(R.string.session_wallet), RequestText.shown(request.walletId), mono = true)
        FieldRow(stringResource(R.string.session_verify_urn), RequestText.shown(request.urn), mono = true)
        BodyText(stringResource(R.string.session_verify_what_it_tells, acknowledgeLabel))
    }
}

/** The seam could not be READ: there is no address to show and no token to acknowledge with, so the only honest
 * action is to tell the desktop this device is giving up on whatever it holds. */
@Composable
fun DeviceVerifyFaultScreen(reason: UiMessage, onGiveUp: () -> Unit) {
    BackHandler { onGiveUp() }
    DisposableEffect(Unit) {
        ScreenSheet.end()
        onDispose { ScreenSheet.end() }
    }
    ScreenScaffold(
        title = stringResource(R.string.session_verify_cannot_show_title),
        help = HelpTopic.REQUEST_UNREADABLE,
        footer = { PrimaryButton(stringResource(R.string.session_tell_and_stop), onGiveUp) },
    ) {
        HintCard(
            text = stringResource(R.string.session_verify_cannot_show_body, reason.text()),
            tone = NoticeTone.Danger,
            title = stringResource(R.string.session_verify_cannot_show_title),
        )
        BodyText(stringResource(R.string.session_verify_cannot_show_stop))
    }
}

/** The outcome of a relayed look, in the user's words. */
@Composable
fun DeviceVerifyNotice(outcome: DeviceVerifyState.Outcome, modifier: Modifier = Modifier) {
    val (text, tone) = when (outcome) {
        DeviceVerifyState.Outcome.ACKNOWLEDGED ->
            stringResource(R.string.session_verify_outcome_acknowledged) to NoticeTone.Info
        DeviceVerifyState.Outcome.LATE ->
            stringResource(R.string.session_verify_outcome_late) to NoticeTone.Warning
        DeviceVerifyState.Outcome.SESSION_GONE ->
            stringResource(R.string.session_verify_outcome_session_gone) to NoticeTone.Warning
        DeviceVerifyState.Outcome.DEVICE_FAULT ->
            stringResource(R.string.session_verify_outcome_device_fault) to NoticeTone.Danger
    }
    val role = stringResource(R.string.session_verify_outcome_role)
    HintCard(text, modifier.semantics { contentDescription = role }, tone = tone)
}

/** The one control that answers the desktop, named once so the screen and its test agree. */
@StringRes
val ACKNOWLEDGE_LABEL: Int = R.string.session_verify_acknowledge
