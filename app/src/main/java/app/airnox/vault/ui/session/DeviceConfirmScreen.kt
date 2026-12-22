package app.airnox.vault.ui.session

import android.os.SystemClock
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextIndent
import app.airnox.vault.R
import app.airnox.vault.chain.NetworkNames
import app.airnox.vault.journal.DurableResult
import app.airnox.vault.journal.JournalField
import app.airnox.vault.text.ProtocolText
import app.airnox.vault.text.RequestText
import app.airnox.vault.text.UiMessage
import app.airnox.vault.transport.SapSession
import app.airnox.vault.ui.address.DeviceChains
import app.airnox.vault.ui.components.AcknowledgeRow
import app.airnox.vault.ui.components.BodyText
import app.airnox.vault.ui.components.FieldRow
import app.airnox.vault.ui.components.HelpTopic
import app.airnox.vault.ui.components.HintCard
import app.airnox.vault.ui.components.LowEmphasisButton
import app.airnox.vault.ui.components.MonoText
import app.airnox.vault.ui.components.NetworkBadge
import app.airnox.vault.ui.components.NoticeTone
import app.airnox.vault.ui.components.PrimaryButton
import app.airnox.vault.ui.components.ScreenScaffold
import app.airnox.vault.ui.components.ScreenSheet
import app.airnox.vault.ui.components.SectionCaption
import app.airnox.vault.ui.components.AirNoxCard
import app.airnox.vault.ui.components.text
import app.airnox.vault.ui.journal.amountLineOf
import app.airnox.vault.ui.theme.Dimens
import app.airnox.vault.ui.theme.AirNoxTheme
import app.airnox.vault.ui.theme.figures
import app.airnox.vault.ui.theme.itemHeader
import app.airnox.vault.wallet.WalletNames
import kotlinx.coroutines.delay
import app.airnox.vault.ui.components.dropObscuredTouches

/** The confirm screen: the one place this device asks a human whether to sign. It shows only what the device
 * derived. An unanswered request is declined for the user when its window ends. */
@Composable
fun DeviceConfirmScreen(
    request: DeviceSignRequest,
    onApprove: () -> Unit,
    onReject: () -> Unit,
    onTimeout: () -> Unit,
    // THE WINDOW AND THE CLOCK, AS SEAMS — the same shape the scan screen gives its camera, and for the same reason:
    // the production values cannot be driven from a test.
    windowMs: Long? = null,
    nowMs: () -> Long = { SystemClock.elapsedRealtime() },
    // When the window starts, on [nowMs]'s clock: the moment a controller recorded the screen as opened, so the
    // two count to the same deadline. Null starts it at this screen's first composition.
    startedAtMs: Long? = null,
    // What the link needs of the person while they decide (over NFC: keep the phone on the reader), above the
    // answer buttons so it stays in view; null for none.
    hint: UiMessage? = null,
) {
    // Keyed on the token so a NEW request re-arms the controls; within one request, the first answer is the
    // only answer. The flow already rebuilds this screen per token, and this survives if that ever changes.
    // Saved, so a recreation of the activity does not offer Accept again over an answer already given.
    var answered by rememberSaveable(request.token) { mutableStateOf(false) }
    val answer = { relay: () -> Unit ->
        if (!answered) {
            answered = true
            relay()
        }
    }

    // A help sheet belongs to the screen it was opened over: one over whatever came before this request ends as the
    // request takes over, and one opened over this request ends with it (answered, timed out, or the next token).
    DisposableEffect(request.token) {
        ScreenSheet.end()
        onDispose { ScreenSheet.end() }
    }

    // THE DEADLINE, declared above the fail-closed early return so both forms of the screen run it. The loop only
    // repaints — expiry is decided from the clock, so a tick that arrives late or not at all cannot extend the
    // window.
    val platformWindowMs = rememberHeldRequestWindowMs()
    val totalMs = windowMs ?: platformWindowMs
    val windowStartMs = rememberSaveable(request.token) { startedAtMs ?: nowMs() }
    var elapsedMs by remember(request.token) { mutableStateOf(nowMs() - windowStartMs) }
    // Read through rememberUpdatedState because the LAUNCHED EFFECT captures its closure once, for the
    // whole life of the token: every other caller below rebuilds its lambda on each recomposition, so only
    // this one can go stale. Both halves are read the same way so neither can drift.
    val currentTimeout by rememberUpdatedState(onTimeout)
    val currentAnswer by rememberUpdatedState(answer)
    if (ConfirmDeadline.isBounded(totalMs)) {
        LaunchedEffect(request.token, totalMs) {
            while (true) {
                val elapsed = nowMs() - windowStartMs
                elapsedMs = elapsed
                if (ConfirmDeadline.expired(elapsed, totalMs)) break
                delay(ConfirmDeadline.TICK_MS)
            }
            currentAnswer { currentTimeout() }
        }
    }

    // Disabled once an answer is out, rather than swallowed: a back press that does nothing is how a screen
    // whose decline could not be relayed becomes one with no exit at all.
    BackHandler(enabled = !answered) { answer(onReject) }

    // The title names the wallet that signs: by the name this device keeps for it, cleaned of what draws nothing and
    // shown as typed, else by its id as the request carried it.
    val title = stringResource(
        if (request.isTransaction) R.string.session_confirm_transaction_for else R.string.session_sign_message_for,
        WalletNames.clean(request.walletName).ifEmpty { RequestText.shown(request.walletId) },
    )

    val undisplayable = request.undisplayable
    if (undisplayable != null) {
        // FAIL CLOSED. There is no approve control at all on this path — not a disabled one, not a hidden
        // one. A user must never be able to sign what this device declined to show them.
        ScreenScaffold(
            title = stringResource(R.string.session_cannot_show_title),
            help = HelpTopic.REQUEST_UNREADABLE,
            footer = {
                hint?.let { HintCard(it.text()) }
                DeadlineRow(elapsedMs, totalMs, answered, ConfirmDeadline.AUTO_DECLINES)
                PrimaryButton(stringResource(DECLINE), { answer(onReject) })
            },
        ) {
            // The refusal's own headline in the warning's weight, under the light screen title.
            HintCard(
                text = stringResource(
                    R.string.session_will_not_sign,
                    undisplayable.reason.text(),
                ),
                tone = NoticeTone.Danger,
                title = stringResource(R.string.session_cannot_show_title),
            )
            BodyText(stringResource(R.string.session_decline_it_here))
            FieldRow(stringResource(R.string.session_wallet), RequestText.shown(request.walletId), mono = true)
        }
        return
    }

    // Unticked for every new request: an acknowledgement that survived the request it was about would be
    // consent to something the user never saw.
    var acknowledged by remember(request.token) { mutableStateOf(false) }
    val gated = request.requiresAcknowledgement && !acknowledged

    // A large title wraps rather than cutting the wallet's name.
    ScreenScaffold(
        title = title,
        help = HelpTopic.SIGNING,
        largeTitle = true,
        footer = {
            hint?.let { HintCard(it.text()) }
            DeadlineRow(elapsedMs, totalMs, answered, ConfirmDeadline.AUTO_DECLINES)
            // Disabled once any answer is out, the deadline's included. A request a system rule blocked has no Accept
            // at all.
            if (!request.policyBlocked) {
                PrimaryButton(
                    stringResource(ACCEPT),
                    { answer(onApprove) },
                    Modifier.dropObscuredTouches(),
                    enabled = !gated && !answered,
                )
            }
            LowEmphasisButton(
                stringResource(DECLINE),
                { answer(onReject) },
                Modifier.align(Alignment.CenterHorizontally),
                danger = true,
            )
        },
    ) {
        // WHAT IT IS, AT A GLANCE: the risk, the action and its standard, all read off what the device derived
        // ([actionCardOf]); the rows below are what is being agreed to.
        val card = actionCardOf(request)
        AirNoxCard(Modifier.semantics(mergeDescendants = true) {}) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionCaption(stringResource(R.string.signing_action_caption), Modifier.weight(1f))
                Text(
                    text = stringResource(card.risk.word),
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                    color = when (card.risk) {
                        SigningRisk.LOW -> AirNoxTheme.colors.success
                        SigningRisk.MEDIUM, SigningRisk.UNKNOWN -> AirNoxTheme.colors.warning
                        SigningRisk.HIGH -> AirNoxTheme.colors.danger
                    },
                )
            }
            Spacer(Modifier.height(Dimens.spaceXs))
            Text(
                text = stringResource(card.action.words),
                style = MaterialTheme.typography.itemHeader,
                color = AirNoxTheme.colors.textPrimary,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
            val standards = listOfNotNull(card.standard, card.envelope).map { stringResource(it) }
            if (standards.isNotEmpty()) {
                Spacer(Modifier.height(Dimens.spaceXs))
                Text(
                    text = standards.singleOrNull()
                        ?: stringResource(R.string.signing_standard_with_envelope, standards[0], standards[1]),
                    style = MaterialTheme.typography.labelMedium.figures(),
                    color = AirNoxTheme.colors.textSecondary,
                    textAlign = TextAlign.End,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        // The system rules' refusal first, in the rule's own sentence: nothing below may be accepted.
        if (request.policyBlocked) {
            HintCard(
                text = stringResource(R.string.session_filter_refused, request.policyRefusal),
                tone = NoticeTone.Danger,
            )
        }

        // A test network is marked as one, before any amount or address: its name alone is easy to read past.
        if (request.onTestNetwork) {
            HintCard(text = stringResource(R.string.session_testnet_mark), tone = NoticeTone.Info)
        }

        // WHAT THE TRANSACTION DOES, ONCE, ABOVE THE SIGNATURES. On a UTXO chain each signature covers one input and
        // none of them contains where the money goes — that is in the transaction, and this is the only place it can
        // be shown.
        request.items.firstOrNull()?.let { first ->
            TransactionSummary(request.transaction, first.chainKey, first.screening)
        }
        // Whether it actually SPOKE, which is what the per-item cards below must not contradict.
        val describedAbove = request.describedAbove

        // WHAT EACH ITEM DOES FIRST, in the order a person checks it: the operation and the network in one line, the
        // amount, the payee with its picture, the fees, then what the device found. The digest comes after, behind its
        // own button.
        request.items.forEachIndexed { i, item ->
            if (request.items.size > 1) {
                SectionCaption(stringResource(R.string.session_item_caption, i + 1, request.items.size))
            }
            // A message carries an operation only when it is a token permission ([DeviceSignRequest.of]).
            val operates = request.isTransaction || request.isPermit
            val read = operates && isRead(item.screening)
            // The caption says these came off the bytes, so it stands only over an item the device read.
            if (read) SectionCaption(stringResource(DERIVED_CAPTION))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.semantics(mergeDescendants = true) { heading() },
            ) {
                DeviceChains.tickerOf(item.chainKey)?.let { ticker ->
                    NetworkBadge(ticker)
                    Spacer(Modifier.width(Dimens.spaceM))
                }
                val operation = item.screening?.takeIf { read }?.let { stringResource(it.kind.label(item.chainKey)) }
                // The dot only separates on sight; TalkBack reads the two as a pause instead.
                val spoken = operation?.let { stringResource(R.string.session_item_header_spoken, it, item.chainTitle) }
                Text(
                    text = operation?.let { stringResource(R.string.session_item_header, it, item.chainTitle) }
                        ?: item.chainTitle,
                    style = MaterialTheme.typography.itemHeader,
                    color = AirNoxTheme.colors.textPrimary,
                    modifier = if (spoken != null) Modifier.semantics { contentDescription = spoken } else Modifier,
                )
            }
            // A defence: the core refuses a request whose items are on different networks. Were one to come, the mark
            // would stand under the test network's own name.
            if (item.testnet && !request.onTestNetwork) {
                HintCard(text = stringResource(R.string.session_testnet_mark), tone = NoticeTone.Info)
            }
            // Which key signs, under the network it signs on.
            if (item.derivationPath.isNotEmpty()) {
                FieldRow(
                    stringResource(R.string.session_path),
                    stringResource(
                        R.string.session_path_value,
                        ProtocolText.of(RequestText.shown(item.derivationPath)),
                        RequestText.shown(item.derivationType),
                    ),
                    mono = true,
                )
            }
            if (operates) {
                // It is told whether the transaction above spoke, so an unreadable ITEM never says the device
                // cannot tell you what the TRANSACTION does while that very answer sits a few rows up.
                DerivedFacts(item, describedAbove, request.token, paysFee = request.isTransaction)
            }
            // TON: the account the funds leave, device-derived, under the payee: which account pays is part of what
            // the item does, read before any acknowledgement.
            if (request.walletVersion.isNotEmpty()) {
                FieldRow(stringResource(R.string.session_from), item.fromAddress, mono = true)
            }
            if (operates) FindingNotices(item.screening, item.chainKey)
        }

        if (!request.isTransaction) MessageBody(request)

        // The rules' other findings: a WARN is shown and not enforced.
        request.items.firstOrNull()?.let { first ->
            for (finding in request.policyFindings) {
                if (finding.severity != SapSession.ScreenedOperation.Severity.BLOCK) {
                    HintCard(text = finding.text(first.chainKey, first.screening?.zeroAllowanceOf(finding, first.chainKey) ?: ZeroAllowance.NONE), tone = finding.severity.tone())
                }
            }
        }

        if (request.requiresAcknowledgement) {
            AcknowledgeRow(
                // An unread item alone is acknowledged as what it is; a danger finding keeps its own wording.
                text = stringResource(if (request.acknowledgesUnreadItemOnly) ACKNOWLEDGE_UNREADABLE else ACKNOWLEDGE),
                checked = acknowledged,
                onCheckedChange = { acknowledged = it },
                modifier = Modifier.dropObscuredTouches(),
            )
        }

        // OVER WHAT IT SIGNS. Every string here but the digest came with the request, so each is escaped.
        SectionCaption(stringResource(R.string.session_verified_caption))
        // TON: the contract the request signs for; the account the funds leave under it stands in its item above.
        if (request.walletVersion.isNotEmpty()) {
            FieldRow(
                stringResource(R.string.session_wallet_contract),
                RequestText.shown(request.contractLabel),
                mono = false,
            )
        }
        request.items.forEachIndexed { i, item ->
            if (request.items.size > 1) {
                SectionCaption(stringResource(R.string.session_item_caption, i + 1, request.items.size))
            }
            // A kind whose digest IS the body shows those bytes once, as the message above. The digest is behind a
            // button: it is there to compare, not to read.
            if (item.digestHex.isNotEmpty()) {
                var digestShown by rememberSaveable(request.token) { mutableStateOf(false) }
                if (digestShown) FieldRow(stringResource(R.string.session_digest), item.digestHex, mono = true)
                LowEmphasisButton(
                    stringResource(if (digestShown) R.string.session_hide_digest else R.string.session_show_digest),
                    { digestShown = !digestShown },
                )
            }
            FieldRow(stringResource(R.string.session_digest_profile), RequestText.shown(item.digestProfileId), mono = true)
        }

        // Where everything above came from, in one line; the rest is the help topic's.
        HintCard(
            text = stringResource(
                if (request.isTransaction) R.string.session_no_meta_transaction else R.string.session_no_meta_message,
            ),
            tone = if (request.isTransaction) NoticeTone.Info else NoticeTone.Warning,
        )
    }
}


/** The message bytes themselves. A message-confirm screen that could not show the body would be asking for a
 * signature over something invisible, so the hex is always available (open, or one tap away under honest text) and
 * the text only when it is honestly text (see [DeviceSignRequest.printableText]). */
@Composable
private fun MessageBody(request: DeviceSignRequest) {
    val domain = RequestText.shown(request.messageKind).ifEmpty { stringResource(R.string.session_message_unknown_domain) }
    SectionCaption(stringResource(R.string.session_message_caption, domain))
    val text = request.messageText
    if (request.isPermit) {
        val wrapped = with(LocalDensity.current) { Dimens.spaceXxxl.toSp() }
        AirNoxCard {
            Text(
                text = RequestText.shownLines(text.orEmpty()),
                style = MaterialTheme.typography.bodyLarge.copy(
                    textDirection = TextDirection.Ltr,
                    textIndent = TextIndent(restLine = wrapped),
                ),
                color = AirNoxTheme.colors.textSecondary,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        return
    }
    // Readable text is still the request's own: anything but printable ASCII, a space and a line break is escaped.
    if (text != null) AirNoxCard { BodyText(RequestText.shownText(text)) }
    val bytes = request.messageHex.length / 2
    SectionCaption(pluralStringResource(R.plurals.session_message_bytes_caption, bytes, bytes))
    // Behind a button when the text above already shows them; the bytes ARE the message when it is not text.
    var bytesShown by rememberSaveable(request.token) { mutableStateOf(false) }
    if (text == null || bytesShown) AirNoxCard { MonoText(request.messageHex) }
    if (text != null) {
        LowEmphasisButton(
            stringResource(if (bytesShown) R.string.session_hide_bytes else R.string.session_show_bytes),
            { bytesShown = !bytesShown },
        )
    }
    if (text == null) {
        HintCard(text = stringResource(R.string.session_message_not_text), tone = NoticeTone.Warning)
    }
}

/** The seam could not be READ. */
@Composable
fun DeviceConfirmFaultScreen(reason: UiMessage, onGiveUp: () -> Unit) {
    BackHandler { onGiveUp() }
    // As the confirm screen: a sheet over what came before ends as this takes over, and one opened here ends with it.
    DisposableEffect(Unit) {
        ScreenSheet.end()
        onDispose { ScreenSheet.end() }
    }
    ScreenScaffold(
        title = stringResource(R.string.session_cannot_read_title),
        help = HelpTopic.REQUEST_UNREADABLE,
        footer = { PrimaryButton(stringResource(R.string.session_tell_and_stop), onGiveUp) },
    ) {
        HintCard(
            text = stringResource(R.string.session_cannot_read_body, reason.text()),
            tone = NoticeTone.Danger,
            title = stringResource(R.string.session_cannot_read_title),
        )
        BodyText(stringResource(R.string.session_cannot_read_nothing_signed))
    }
}

/** The outcome of a relayed decision, in the user's words ([DecisionLine]). Shown after the confirm screen
 * resolves; the LATE and SESSION_GONE cases exist so a user is never told "signed" for a decision the peer never
 * received. */
@Composable
fun DeviceDecisionNotice(
    decision: DeviceConfirmState.Decision,
    sent: SapSession.BroadcastReceipt? = null,
    refusal: DurableResult.Cause? = null,
    modifier: Modifier = Modifier,
    about: DeviceSignRequest? = null,
    delivered: Boolean? = true,
) {
    val line = DecisionLine.of(
        decision, sent != null, delivered, about?.kind == SapSession.PendingSignature.Kind.MESSAGE, refusal,
    )
    // [sent] is already bound to OUR signature by the seam, so its hash cannot be another operation's.
    val text = if (sent != null && line == R.string.session_decision_sent) {
        stringResource(line, ProtocolText.of(sent.txHash))
    } else {
        stringResource(line)
    }
    val tone = when (decision) {
        DeviceConfirmState.Decision.SIGNED -> NoticeTone.Info
        DeviceConfirmState.Decision.REJECTED,
        DeviceConfirmState.Decision.DEVICE_FAULT,
        DeviceConfirmState.Decision.JOURNAL_REFUSED,
        -> NoticeTone.Danger
        DeviceConfirmState.Decision.TIMED_OUT,
        DeviceConfirmState.Decision.SIGN_FAILED,
        DeviceConfirmState.Decision.LATE,
        DeviceConfirmState.Decision.WITHDRAWN,
        DeviceConfirmState.Decision.SESSION_GONE,
        -> NoticeTone.Warning
    }
    val role = stringResource(R.string.session_decision_role)
    val title = about?.let(::decisionAbout)?.let { what ->
        val line = what.line?.text()
        when {
            line != null -> stringResource(R.string.session_decision_about_line, line, what.network)
            what.message -> stringResource(R.string.session_decision_about_msg, what.network)
            else -> stringResource(R.string.session_decision_about_tx, what.network)
        }
    }
    HintCard(
        text,
        modifier.semantics { contentDescription = role },
        tone = tone,
        icon = decisionIcon(decision),
        title = title,
    )
}

/** What a decision notice names: the journal's [line] for the request when it has one, its [network], its kind. */
internal data class DecisionAbout(val line: UiMessage?, val network: String, val message: Boolean)

/** What the notice says was decided, from the request's journal record ([SessionJournal.summaryOf]), so the notice
 * and the journal name a decision alike: the payee and its amount ([amountLineOf]) when exactly one item names a
 * payee, and the network in a sentence. */
internal fun decisionAbout(request: DeviceSignRequest): DecisionAbout? {
    val first = request.items.firstOrNull() ?: return null
    val record = SessionJournal.summaryOf(request)
    // One payee or none: a line naming the first of several would read as the only one.
    val payees = record.items.count { it.texts[JournalField.TO] != null }
    return DecisionAbout(
        line = if (payees == 1) amountLineOf(record) else null,
        network = NetworkNames.inSentence(first.chainKey),
        message = !request.isTransaction,
    )
}

/** What the notice says when the journal refused an approval, by [cause]: what was not done, and what to do. */
@StringRes
internal fun journalRefusalText(cause: DurableResult.Cause?): Int = when (cause) {
    DurableResult.Cause.STORAGE -> R.string.journal_refused_storage
    DurableResult.Cause.KEY_NOT_HELD -> R.string.journal_refused_locked
    DurableResult.Cause.FAULT, null -> R.string.journal_refused_fault
}

/** The notice's picture: a signature on its way back to the desktop, and nothing for any other outcome — a
 * fingerprint on a decline or a fault would draw the one thing that did not happen. */
@DrawableRes
internal fun decisionIcon(decision: DeviceConfirmState.Decision): Int? =
    if (decision == DeviceConfirmState.Decision.SIGNED) R.drawable.ic_fingerprint else null

/** The two answers, worded once. */
@StringRes
val ACCEPT: Int = R.string.session_accept

@StringRes
val DECLINE: Int = R.string.session_decline

/** The acknowledgement the user must tick before Accept, when the device derived something dangerous. */
@StringRes
val ACKNOWLEDGE: Int = R.string.session_acknowledge

/** The acknowledgement in place of [ACKNOWLEDGE] when the only reason for it is an item the device could not read
 * ([DeviceSignRequest.acknowledgesUnreadItemOnly]). */
@StringRes
val ACKNOWLEDGE_UNREADABLE: Int = R.string.session_acknowledge_unreadable

/** What the deadline row says once an answer is out, in place of a countdown that no longer applies. */
@StringRes
val ANSWER_SENT: Int = R.string.session_answer_sent
