package app.airnox.vault.ui.session

import androidx.annotation.AnyRes
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import app.airnox.vault.R
import app.airnox.vault.chain.HumanHashInput
import app.airnox.vault.chain.NetworkNames
import app.airnox.vault.text.ProtocolText
import app.airnox.vault.text.RequestText
import app.airnox.vault.text.UiMessage
import app.airnox.vault.transport.SapSession
import app.airnox.vault.transport.SapSession.ScreenedOperation
import app.airnox.vault.transport.SapSession.ScreenedOperation.AmountUnit
import app.airnox.vault.transport.SapSession.ScreenedOperation.Code
import app.airnox.vault.transport.SapSession.ScreenedOperation.Derivation
import app.airnox.vault.transport.SapSession.ScreenedOperation.OperationKind
import app.airnox.vault.transport.SapSession.ScreenedOperation.Severity
import app.airnox.vault.ui.components.FieldRow
import app.airnox.vault.ui.components.HashImage
import app.airnox.vault.ui.components.HintCard
import app.airnox.vault.ui.components.LowEmphasisButton
import app.airnox.vault.ui.components.MonoText
import app.airnox.vault.ui.components.MonoAddress
import app.airnox.vault.ui.components.NoticeTone
import app.airnox.vault.ui.components.SectionCaption
import app.airnox.vault.ui.components.text
import app.airnox.vault.ui.theme.AirNoxTheme
import app.airnox.vault.ui.theme.Dimens
import java.math.BigDecimal

/** What the device DERIVED about a transaction, in the user's words. */

/** The signing family a chain key names, the ONE thing that decides how a derived fact is read. Decided here off
 * the chain key the device parsed, never assumed and never inherited by a later family from an earlier one. */
private enum class Family { EVM, SOLANA, SUI, TRON, TON, OTHER }

private fun familyOf(chainKey: String): Family = when {
    chainKey.startsWith("nt:evm:") -> Family.EVM
    chainKey.startsWith("nt:solana:") -> Family.SOLANA
    chainKey.startsWith("nt:sui:") -> Family.SUI
    chainKey.startsWith("nt:tron:") -> Family.TRON
    chainKey.startsWith("nt:ton:") -> Family.TON
    else -> Family.OTHER
}

/** The operation, named for a human. Never a guess: [OperationKind.UNKNOWN] says so outright — and says it without
 * naming a shape, because "contract call" is an EVM word and a Solana message is a list of instructions. */
@StringRes
fun OperationKind.label(chainKey: String): Int = when (this) {
    OperationKind.NATIVE_TRANSFER -> R.string.signing_op_native_transfer
    OperationKind.CONTRACT_CREATION -> R.string.signing_op_contract_creation
    // ON SUI EVERY ASSET IS AN OBJECT, and an object's Move type is on-chain state rather than part of the
    // transaction. "Token transfer" would name an asset class the bytes do not name; "Asset transfer" claims only
    // what is true.
    OperationKind.TOKEN_TRANSFER -> if (familyOf(chainKey) == Family.SUI) {
        R.string.signing_op_asset_transfer
    } else {
        R.string.signing_op_token_transfer
    }
    OperationKind.ALLOWANCE -> R.string.signing_op_allowance
    OperationKind.SWAP -> R.string.signing_op_swap
    OperationKind.MESSAGE -> R.string.signing_op_message
    OperationKind.UNKNOWN -> R.string.signing_op_unknown
}

/** How hard a finding presses, in the notice vocabulary the rest of the app uses. */
fun Severity.tone(): NoticeTone = when (this) {
    Severity.NOTE -> NoticeTone.Info
    Severity.WARNING -> NoticeTone.Warning
    Severity.MUST_ACKNOWLEDGE -> NoticeTone.Danger
    Severity.BLOCK -> NoticeTone.Danger
}

/** Which sentence a finding gets on this family. The subject is placed by each sentence, because what it is
 * differs: an address, a gas figure, a selector. A wrong reason on this screen is worse than none. */
@AnyRes
fun ScreenedOperation.Finding.textId(chainKey: String, zero: ZeroAllowance = ZeroAllowance.NONE): Int = when (code) {
    // On EVM, Solana and TRON the green list holds an ADDRESS — a contract, a mint. On Sui it holds a Move COIN TYPE
    // (`0xdeeb…::deep::DEEP`), which is what a PTB's type arguments carry and therefore the only subject the device
    // can put to the list at all.
    Code.KNOWN_GOOD_CONTRACT -> if (familyOf(chainKey) == Family.SUI) {
        R.string.signing_finding_known_good_coin_type
    } else {
        R.string.signing_finding_known_good_contract
    }
    Code.UNVERIFIED_CONTRACT -> if (familyOf(chainKey) == Family.SUI) {
        R.string.signing_finding_unverified_coin_type
    } else {
        R.string.signing_finding_unverified_contract
    }
    // A revocation takes the right away, so its allowance must not read as a grant; a zero the device cannot read as
    // a revocation says only that.
    Code.ALLOWANCE -> when (zero) {
        ZeroAllowance.REVOKES -> R.string.signing_finding_allowance_revoked
        ZeroAllowance.UNSURE -> R.string.signing_finding_allowance_zero
        ZeroAllowance.NONE -> R.string.signing_finding_allowance
    }
    Code.UNLIMITED_ALLOWANCE -> R.string.signing_finding_unlimited_allowance
    Code.ALLOWANCE_ADDITIVE -> R.string.signing_finding_allowance_additive
    Code.IMPLAUSIBLE_GAS_FOR_TRANSFER -> R.string.signing_finding_implausible_gas
    Code.UNRECOGNISED_CALL -> R.string.signing_finding_unrecognised_call
    // THE REASON DIFFERS PER FAMILY.
    Code.UNNAMED_TOKEN -> when (familyOf(chainKey)) {
        Family.SUI -> R.string.signing_finding_unnamed_token_sui
        Family.TON -> R.string.signing_finding_unnamed_token_ton
        else -> R.string.signing_finding_unnamed_token
    }
    // Likewise: Solana's unresolvable account comes out of an on-chain address lookup table; Sui's comes
    // out of a transaction step whose OUTPUT the next step points at, which nothing can resolve before
    // the transaction runs.
    Code.UNRESOLVED_ACCOUNT -> when (familyOf(chainKey)) {
        Family.SUI -> R.string.signing_finding_unresolved_account_sui
        else -> R.string.signing_finding_unresolved_account
    }
    // A count, so the one plurals resource here: its subject is how many transfers, and the noun agrees.
    Code.MULTIPLE_TRANSFERS -> R.plurals.signing_finding_multiple_transfers
    // ── the two about the TRANSACTION rather than one signature ───────────────────────────────────────
    // On this chain each signature covers one input, and none of them contains where the money goes: that
    // is in the transaction, which travels beside them. These two say what happened when it did not.
    Code.TRANSACTION_NOT_SUPPLIED -> R.string.signing_finding_transaction_not_supplied
    // NOT a missing piece — a CONTRADICTION, and the one this whole check exists to catch.
    Code.TRANSACTION_NOT_BOUND -> R.string.signing_finding_transaction_not_bound
    // ── a system rule, and a text sent to an account ────────────────────────────────────────────────────────────
    // A system rule matched (the transaction filter): the subject is the address. A BLOCK of it is the
    // refusal the confirm screen states in the rule's own sentence; a WARN is shown with this one.
    Code.SYSTEM_ADDRESS -> R.string.signing_finding_system_address
    // A MESSAGE's note. Its subject is empty; the sentence places nothing.
    Code.TEXT_MAY_CALL -> R.string.signing_finding_text_may_call
    // ── Solana's drains ─────────────────────────────────────────────────────────────────────────────────────────
    // An EMPTY subject means something different for each, so each has a sentence for it rather than a hole: the
    // nonce account or the destination pulled from a lookup table, and a handover to nobody.
    Code.SIGNATURE_NEVER_EXPIRES -> if (subject.isEmpty()) {
        R.string.signing_finding_signature_never_expires_unresolved
    } else {
        R.string.signing_finding_signature_never_expires
    }
    Code.CONTROL_HANDED_OVER -> if (subject.isEmpty()) {
        R.string.signing_finding_control_handed_over_none
    } else {
        R.string.signing_finding_control_handed_over
    }
    Code.ACCOUNT_CLOSED_TO_OTHER -> if (subject.isEmpty()) {
        R.string.signing_finding_account_closed_to_other_unresolved
    } else {
        R.string.signing_finding_account_closed_to_other
    }
}

/** The finding as a message with its subject in place. A subject is a protocol value and can be copied from the
 * request's bytes, so every one is isolated and placed through [RequestText.shown]. */
fun ScreenedOperation.Finding.message(chainKey: String, zero: ZeroAllowance = ZeroAllowance.NONE): UiMessage = when (code) {
    // The subject is the core's decimal count, placed as it came: a subject that is not a number still
    // reads, under the "other" form, rather than throwing on a signing screen.
    Code.MULTIPLE_TRANSFERS ->
        UiMessage.Counted(textId(chainKey, zero), subject.toIntOrNull() ?: 0, listOf(RequestText.shown(subject)))
    else -> UiMessage.of(textId(chainKey, zero), ProtocolText.of(RequestText.shown(subject)))
}

/** [message] as the sentence the screen shows. */
@Composable
fun ScreenedOperation.Finding.text(chainKey: String, zero: ZeroAllowance = ZeroAllowance.NONE): String = message(chainKey, zero).text()

/** The Amount row of [op] on [chainKey]'s network, as [readAmount] reads it: a token named and scaled only off its
 * contract on that network's verified list, else at a scale the signed bytes state, else in smallest units and
 * saying so; a coin at its family's scale with its ticker. */
@Composable
private fun amountRow(op: ScreenedOperation, chainKey: String): String? = when (op.amountUnit) {
    AmountUnit.NONE -> null
    // A send of everything: the transaction names no figure, the chain takes the fee out of what goes.
    AmountUnit.NATIVE_ALL -> stringResource(R.string.signing_amount_native_all)
    else -> readAmount(chainKey, op.amountUnit, op.amount, op.amountDecimals, amountTokenOf(op))?.let { reading ->
        val coin = op.amountUnit == AmountUnit.NATIVE && familyOf(chainKey) == Family.EVM && reading.figure != null
        (if (coin) reading.head() else reading.line()).text()
    }
}

/** [raw], a figure in [chainKey]'s smallest coin unit, as an amount row reads it ([readAmount]); a [fee] as the
 * scaled figure alone, at most [FEE_DIGITS] significant digits, rounded up ([roundedUp]). */
@Composable
private fun coinRow(raw: String, chainKey: String, fee: Boolean = false): String =
    readAmount(chainKey, AmountUnit.NATIVE, raw)?.let { if (fee) it.roundedUp().head() else it.line() }?.text() ?: raw

/** The scale and the unit word a family counts its NATIVE amount in, or null for one this build has no scale for. */
internal data class NativeUnit(val decimals: Int, @StringRes val template: Int)

internal fun nativeUnitOf(chainKey: String): NativeUnit? = when (familyOf(chainKey)) {
    Family.EVM -> NativeUnit(18, R.string.signing_amount_wei)
    Family.SOLANA -> NativeUnit(9, R.string.signing_amount_lamports)
    Family.SUI -> NativeUnit(9, R.string.signing_amount_mist)
    Family.TRON -> NativeUnit(6, R.string.signing_amount_sun)
    Family.TON -> NativeUnit(9, R.string.signing_amount_nanotons)
    Family.OTHER -> null
}

/** A smallest-unit figure at the chain's own scale, exactly, with no zero after its last significant digit: a zero
 * is "0" at any scale. The zeros are cut off the text, not by `stripTrailingZeros`, which Android's runtime
 * returns a zero from unchanged, at its scale: a revoke would read "0.000000 USDC" on the phone. */
internal fun scaled(raw: String, decimals: Int): String = runCatching {
    val plain = BigDecimal(raw).movePointLeft(decimals).toPlainString()
    if ('.' in plain) plain.trimEnd('0').trimEnd('.') else plain
}.getOrDefault(raw)

/** The derived facts for one item and the findings about it. An item this build cannot decode says so plainly:
 * empty rows would read as "the device looked and found nothing remarkable". */
@Composable
fun DerivedFacts(
    item: DeviceSignRequest.Item,
    /** Whether [TransactionSummary] already described the transaction this item belongs to. */
    describedAbove: Boolean = false,
    // The request's token: what the item's open bytes are remembered under, so the next request opens them closed.
    token: Long,
    // Whether signing this item pays a network fee: false for a token permission, a signature that is no transaction,
    // which has no gas, fee or nonce row.
    paysFee: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val op = item.screening
    if (op == null || !isRead(op)) {
        // NO CAPTION HERE. The heading belongs to facts that were read; putting "read from what will be
        // signed" above a card that says the opposite is a contradiction the user has to resolve, on the one
        // screen where nothing may be left for them to resolve.
        HintCard(
            text = if (describedAbove) {
                // The item really is unreadable, and the transaction really was read. Both are true, and
                // this is the sentence that lets a user hold them at once.
                stringResource(R.string.signing_item_unreadable_described_above)
            } else {
                stringResource(R.string.signing_item_unreadable, NetworkNames.inSentence(item.chainKey))
            },
            modifier = modifier,
            tone = if (describedAbove) NoticeTone.Info else NoticeTone.Warning,
        )
        return
    }

    // The caption and the operation are the screen's, above this: the item's header names the operation and the
    // network in one line, under the caption, only when [isRead] holds.
    val family = familyOf(item.chainKey)
    amountRow(op, item.chainKey)?.let {
        FieldRow(stringResource(R.string.signing_row_amount), it, mono = true, large = true)
    }
    // A text sent to the account, or a Solana memo beside the operation it travels with, shown as the text it is, not
    // as bytes. The bytes are the ones the transaction carries, never the text encoded again, which would turn a byte
    // that is not UTF-8 into the three of U+FFFD.
    if (op.messageBytes.isNotEmpty()) {
        val bytes = op.messageBytes
        val text = DeviceSignRequest.printableText(bytes)
        val message = op.kind == OperationKind.MESSAGE
        val label = if (message) R.string.signing_row_message else R.string.signing_row_memo
        FieldRow(stringResource(label), text?.let(RequestText::shownLine) ?: DeviceSignRequest.hex(bytes), mono = text == null)
        if (text != null) {
            // A message's bytes under the caption a signed message's carry, behind the same button; a memo's under their
            // own label.
            if (message) {
                SectionCaption(pluralStringResource(R.plurals.session_message_bytes_caption, bytes.size, bytes.size))
                var shown by rememberSaveable(token) { mutableStateOf(false) }
                if (shown) MonoText(DeviceSignRequest.hex(bytes))
                LowEmphasisButton(
                    stringResource(if (shown) R.string.session_hide_bytes else R.string.session_show_bytes),
                    { shown = !shown },
                )
            } else {
                FieldRow(stringResource(R.string.signing_row_memo_hex), DeviceSignRequest.hex(bytes), mono = true)
            }
        }
    }
    val pictured = picturedParty(op, item.chainKey)
    if (op.recipient.isNotEmpty()) {
        val label = stringResource(recipientLabel(op, family))
        if (pictured == PicturedParty.RECIPIENT) {
            AddressRow(label, item.chainKey, op.recipient)
        } else {
            FieldRow(label, op.recipient, mono = true)
        }
    }
    if (op.spender.isNotEmpty()) {
        FieldRow(stringResource(R.string.signing_row_spender), op.spender, mono = true)
    }
    if (op.counterparty.isNotEmpty()) {
        val label = stringResource(counterpartyLabel(op, family))
        if (pictured == PicturedParty.COUNTERPARTY) {
            AddressRow(label, item.chainKey, op.counterparty)
        } else {
            FieldRow(label, op.counterparty, mono = true)
        }
    }
    // The native leg of an operation whose headline amount is a token — a swap that also hands over ether
    // would otherwise show only what it sells.
    if (op.amountUnit != AmountUnit.NATIVE && op.nativeValue.isNotEmpty() && op.nativeValue != "0") {
        FieldRow(
            stringResource(R.string.signing_row_also_sends),
            coinRow(op.nativeValue, item.chainKey),
            mono = true,
        )
    }
    // A GAS CEILING IS NOT UNIVERSAL, AND WHERE IT EXISTS IT IS NOT ONE UNIT.
    if (paysFee) when (family) {
        Family.EVM -> {
            FieldRow(
                stringResource(R.string.signing_row_gas_limit),
                op.gasLimit.toString(),
                mono = true,
            )
            // THE FEE AND THE NONCE, read out of the preimage: the most this transaction may pay — the gas limit
            // times the max fee (or the gas price) — in the chain's coin, and which nonce it takes, so a replacement
            // of a pending transaction does not pass for a new one.
            if (op.feeCap.isNotEmpty()) {
                FieldRow(
                    stringResource(R.string.signing_row_fee_cap),
                    coinRow(op.feeCap, item.chainKey, fee = true),
                    mono = true,
                )
            }
            if (op.nonce.isNotEmpty()) {
                FieldRow(stringResource(R.string.signing_row_nonce), op.nonce, mono = true)
            }
        }
        Family.SUI -> FieldRow(
            stringResource(R.string.signing_row_gas_budget),
            coinRow(op.gasLimit.toString(), item.chainKey, fee = true),
            mono = true,
        )
        // TRON: a ceiling in SUN on what execution may burn, under TRON's own word. The number matters: a hostile
        // dApp raises it to burn TRX for energy.
        Family.TRON -> FieldRow(
            stringResource(R.string.signing_row_fee_limit),
            coinRow(op.gasLimit.toString(), item.chainKey, fee = true),
            mono = true,
        )
        //   * Solana — no gas figure, but the most the message commits to pay: 5 000 lamports per
        //           signature plus its priority fee, read from the message, in lamports. Shown in SOL with the
        //           lamports beside it, under EVM's caption, because it is the same statement: the fee, at most.
        Family.SOLANA -> if (op.feeCap.isNotEmpty()) {
            FieldRow(
                stringResource(R.string.signing_row_fee_cap),
                coinRow(op.feeCap, item.chainKey, fee = true),
                mono = true,
            )
        }
        else -> Unit
    }
}

/** What the beneficiary of a transfer IS, which is not the same thing on every chain. */
@StringRes
private fun recipientLabel(op: ScreenedOperation, family: Family): Int =
    if (family == Family.SOLANA && op.kind == OperationKind.TOKEN_TRANSFER) {
        R.string.signing_row_to_token_account
    } else {
        R.string.signing_row_to
    }

/** What the counterparty IS: a payee for a plain send, a token on Solana, the package whose code runs on Sui, the
 * called contract on EVM. A PTB that transfers nothing and only calls code has no payee, so the only counterparty
 * there is is the code — and the core fills this field then only when the whole PTB runs ONE package's code. */
@StringRes
private fun counterpartyLabel(op: ScreenedOperation, family: Family): Int = when {
    op.kind == OperationKind.NATIVE_TRANSFER || op.kind == OperationKind.MESSAGE -> R.string.signing_row_to
    family == Family.SOLANA -> R.string.signing_row_token_mint
    family == Family.SUI -> R.string.signing_row_package
    else -> R.string.signing_row_contract
}

/** Which of an operation's rows carries the hh picture. */
internal enum class PicturedParty { RECIPIENT, COUNTERPARTY }

/** WHICH ROW CARRIES THE hh PICTURE: the one whose address is the account the user chose on the desktop, so the
 * two pictures can be compared. EXCEPT ON SOLANA, where that row is a TOKEN ACCOUNT: the recipient's wallet is not
 * in the message, and a picture that can never match teaches users to ignore pictures, so there is none. */
internal fun picturedParty(op: ScreenedOperation, chainKey: String): PicturedParty? = when (op.kind) {
    // A MESSAGE pays the same payee a plain send does: the account the user chose on the desktop.
    OperationKind.NATIVE_TRANSFER, OperationKind.MESSAGE -> PicturedParty.COUNTERPARTY
    OperationKind.TOKEN_TRANSFER -> if (familyOf(chainKey) == Family.SOLANA) null else PicturedParty.RECIPIENT
    else -> null
}

/** [address] whole under [label], the label as a [FieldRow] draws it: the address block, with the hh picture of
 * [address] on [chainKey]'s chain beside the address in groups. An address that does not parse there gets an empty
 * picture of the same size, so a row that should carry one never silently looks like one that should not. */
@Composable
private fun AddressRow(label: String, chainKey: String, address: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = Dimens.spaceS)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = AirNoxTheme.colors.textSecondary)
        Spacer(Modifier.height(Dimens.spaceXxs))
        MonoAddress(
            address,
            picture = remember(chainKey, address) { HumanHashInput.ofChainKey(chainKey, address) },
        )
    }
}

/** WHAT THE TRANSACTION DOES, rendered ONCE above the per-input cards. */
@Composable
fun TransactionSummary(
    tx: SapSession.ScreenedTransaction?,
    chainKey: String,
    op: ScreenedOperation?,
    modifier: Modifier = Modifier,
) {
    if (tx == null || !tx.hasAnything) return

    // With nothing derived the findings come first, because then they are the whole message.
    if (tx.derivation != Derivation.DERIVED) {
        for (finding in tx.findings) {
            HintCard(text = finding.text(chainKey, op?.zeroAllowanceOf(finding, chainKey) ?: ZeroAllowance.NONE), modifier = modifier, tone = finding.severity.tone())
        }
        return
    }

    SectionCaption(stringResource(TRANSACTION_CAPTION))
    FieldRow(
        stringResource(R.string.signing_row_leaving),
        coinRow(tx.totalLeaving, chainKey),
        mono = true,
    )
    for (out in tx.outputs) {
        // THE ADDRESS HAS A ROW OF ITS OWN, the address block with its hh picture, and the amount follows.
        val label = stringResource(if (out.returnsToSender) R.string.signing_row_back_to_you else R.string.signing_row_to)
        if (out.address.isEmpty()) {
            FieldRow(label, stringResource(R.string.signing_unnameable_payee), mono = true)
            HashImage(null)
        } else {
            AddressRow(label, chainKey, out.address)
        }
        FieldRow(stringResource(R.string.signing_row_amount), coinRow(out.value, chainKey), mono = true, large = true)
    }
    // THE FEE IS READ FROM THE CHAIN: the core fills it only from the transactions that created the coins,
    // each hashed to the id its input names, and refuses a Bitcoin request without them — so it is derived, and sits
    // under "Fee" like every other row here.
    if (tx.fee.isNotEmpty()) {
        FieldRow(
            stringResource(R.string.signing_row_fee),
            coinRow(tx.fee, chainKey, fee = true),
            mono = true,
        )
    }
    for (finding in tx.findings) {
        HintCard(text = finding.text(chainKey, op?.zeroAllowanceOf(finding, chainKey) ?: ZeroAllowance.NONE), modifier = modifier, tone = finding.severity.tone())
    }
    HintCard(text = stringResource(R.string.signing_tx_checked), modifier = modifier, tone = NoticeTone.Info)
}

/** Whether the device read [op] off the bytes: the one condition under which the screen captions an item with
 * [DERIVED_CAPTION] and names its operation, and [DerivedFacts] shows rows rather than saying it could not read
 * them. */
internal fun isRead(op: ScreenedOperation?): Boolean = op != null && op.derivation != Derivation.NOT_AVAILABLE

/** Every finding about one item, each at the severity the device gave it. */
@Composable
fun FindingNotices(op: ScreenedOperation?, chainKey: String, modifier: Modifier = Modifier) {
    if (op == null) return
    for (finding in op.findings) {
        HintCard(text = finding.text(chainKey, op.zeroAllowanceOf(finding, chainKey)), modifier = modifier, tone = finding.severity.tone())
    }
}

/** The heading over what the device read for itself, named once so the screen and its tests agree. */
@StringRes
val DERIVED_CAPTION: Int = R.string.signing_derived_caption

/** The heading over the TRANSACTION, as opposed to over one signature. */
@StringRes
val TRANSACTION_CAPTION: Int = R.string.signing_transaction_caption
