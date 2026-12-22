package app.airnox.vault.ui.session

import androidx.annotation.StringRes
import app.airnox.vault.R
import app.airnox.vault.transport.SapSession.ScreenedOperation
import app.airnox.vault.transport.SapSession.ScreenedOperation.AmountUnit
import app.airnox.vault.transport.SapSession.ScreenedOperation.Code
import app.airnox.vault.transport.SapSession.ScreenedOperation.Derivation
import app.airnox.vault.transport.SapSession.ScreenedOperation.Finding
import app.airnox.vault.transport.SapSession.ScreenedOperation.OperationKind
import app.airnox.vault.transport.SapSession.ScreenedOperation.Severity
import app.airnox.vault.ui.address.DeviceChains
import java.math.BigDecimal
import java.math.BigInteger

/** The confirm screen's action card, read off a [DeviceSignRequest]: how risky the request is, what it does in two
 * or three words, and the standard it runs under when the device knows it. Every answer comes from what the device
 * derived itself; what it could not read is [SigningRisk.UNKNOWN], never a guess. */

/** The risk word and its weight. Declared from the mildest up: a request of several items shows its highest. */
internal enum class SigningRisk(@StringRes val word: Int) {
    LOW(R.string.signing_risk_low),
    MEDIUM(R.string.signing_risk_medium),
    UNKNOWN(R.string.signing_risk_unknown),
    HIGH(R.string.signing_risk_high),
}

/** What the request does, as the card's middle line says it. */
internal enum class SigningAction(@StringRes val words: Int) {
    MESSAGE_SIGNING(R.string.signing_action_message),
    TRANSFER(R.string.signing_action_transfer),
    TOKEN_TRANSFER(R.string.signing_action_token_transfer),
    ASSET_TRANSFER(R.string.signing_action_asset_transfer),
    APPROVAL(R.string.signing_action_approval),
    REVOCATION(R.string.signing_action_revocation),
    SWAP(R.string.signing_action_swap),
    DEPLOYMENT(R.string.signing_action_deployment),
    TEXT(R.string.signing_action_text),
    SEVERAL(R.string.signing_action_several),
    UNKNOWN(R.string.signing_action_unknown),
}

/** One card: [standard] is the protocol the call follows (EIP-191, ERC-20) and [envelope] the transaction's own
 * type (EIP-1559, EIP-2930), each null when the device does not know one; the screen shows them in that order. */
internal data class ActionCard(
    val risk: SigningRisk,
    val action: SigningAction,
    @StringRes val standard: Int?,
    @StringRes val envelope: Int? = null,
)

/** A message signature is LOW, except a token permission, which is weighed as the allowance it grants. Every
 * finding then lifts the risk, and a request a system rule refused is HIGH. */
internal fun actionCardOf(request: DeviceSignRequest): ActionCard {
    val card = readCard(request)
    val findings = request.items.flatMap { it.screening?.findings.orEmpty() } +
        request.transaction?.findings.orEmpty() + request.policyFindings
    val lifted = findings.maxOfOrNull { liftOf(it) } ?: SigningRisk.LOW
    return card.copy(risk = if (request.policyBlocked) SigningRisk.HIGH else maxOf(card.risk, lifted))
}

// What the request does, before its findings are weighed.
private fun readCard(request: DeviceSignRequest): ActionCard {
    if (request.isPermit) {
        val item = request.items.firstOrNull()
        return itemCard(item?.screening, item?.chainKey.orEmpty()).copy(standard = R.string.signing_standard_eip712)
    }
    if (!request.isTransaction) {
        val standard = if (request.messageKind == EIP191_KIND) R.string.signing_standard_eip191 else null
        return ActionCard(SigningRisk.LOW, SigningAction.MESSAGE_SIGNING, standard)
    }
    val first = request.items.firstOrNull() ?: return ActionCard(SigningRisk.UNKNOWN, SigningAction.UNKNOWN, null)
    val tx = request.transaction
    if (tx != null && tx.derivation == Derivation.DERIVED && tx.totalLeaving.isNotEmpty()) {
        return ActionCard(coinRisk(first.chainKey, tx.totalLeaving, tx.fee), SigningAction.TRANSFER, null)
    }
    val cards = request.items.map { itemCard(it.screening, it.chainKey) }
    val highest = cards.maxOf { it.risk }
    return ActionCard(
        if (highest == SigningRisk.MEDIUM) wholeRequestRisk(request.items) else highest,
        cards.map { it.action }.distinct().singleOrNull() ?: SigningAction.SEVERAL,
        cards.map { it.standard }.distinct().singleOrNull(),
        cards.map { it.envelope }.distinct().singleOrNull(),
    )
}

/** A request whose items are each a MEDIUM send or a LOW revocation, weighed as a whole: the base coin every item
 * moves plus every item's fee, summed, against their one network's line ([coinRisk]). */
private fun wholeRequestRisk(items: List<DeviceSignRequest.Item>): SigningRisk {
    val chainKey = items.first().chainKey
    if (items.any { it.chainKey != chainKey }) return SigningRisk.UNKNOWN
    val ops = items.map { it.screening ?: return SigningRisk.UNKNOWN }
    val moved = sumOf(ops.map { if (it.kind == OperationKind.NATIVE_TRANSFER) it.amount else it.nativeValue })
    val fees = ops.map { feeOf(it, chainKey) }
    return coinRisk(chainKey, moved ?: "", fees.takeIf { null !in it }?.let { sumOf(it.filterNotNull()) })
}

// The sum of [raws] as plain digits, or null when any of them is not plain digits.
private fun sumOf(raws: List<String>): String? =
    if (raws.all(::isDigits)) raws.fold(BigInteger.ZERO) { sum, raw -> sum + BigInteger(raw) }.toString() else null

/** One item, before its findings. A base-coin send is MEDIUM below its network's [smallTransferOf], else HIGH; an
 * allowance is LOW only when it provably takes rights away; whatever the device cannot read is UNKNOWN. */
internal fun itemCard(op: ScreenedOperation?, chainKey: String): ActionCard {
    if (op == null || !isRead(op)) return ActionCard(SigningRisk.UNKNOWN, SigningAction.UNKNOWN, null)
    val sendsAll = op.amountUnit == AmountUnit.NATIVE_ALL
    val card = when (op.kind) {
        OperationKind.NATIVE_TRANSFER -> ActionCard(
            when {
                sendsAll -> SigningRisk.HIGH
                // A TON message may carry the whole balance (its send mode), which the amount does not say.
                chainKey.startsWith(TON_PREFIX) -> SigningRisk.HIGH
                op.amountUnit == AmountUnit.NATIVE -> coinRisk(chainKey, op.amount, feeOf(op, chainKey))
                else -> SigningRisk.UNKNOWN
            },
            SigningAction.TRANSFER,
            null,
        )
        OperationKind.TOKEN_TRANSFER -> ActionCard(
            SigningRisk.HIGH,
            if (chainKey.startsWith(SUI_PREFIX)) SigningAction.ASSET_TRANSFER else SigningAction.TOKEN_TRANSFER,
            tokenStandardOf(chainKey),
        )
        OperationKind.ALLOWANCE -> when {
            op.zeroAllowance(chainKey) == ZeroAllowance.REVOKES -> ActionCard(SigningRisk.LOW, SigningAction.REVOCATION, null)
            grants(op) -> ActionCard(SigningRisk.HIGH, SigningAction.APPROVAL, null)
            else -> ActionCard(SigningRisk.UNKNOWN, SigningAction.APPROVAL, null)
        }
        OperationKind.SWAP -> ActionCard(SigningRisk.HIGH, SigningAction.SWAP, null)
        OperationKind.CONTRACT_CREATION -> ActionCard(SigningRisk.UNKNOWN, SigningAction.DEPLOYMENT, null)
        OperationKind.MESSAGE -> ActionCard(SigningRisk.UNKNOWN, SigningAction.TEXT, null)
        OperationKind.UNKNOWN -> ActionCard(SigningRisk.UNKNOWN, SigningAction.UNKNOWN, null)
    }
    return card.copy(envelope = envelopeOf(op, chainKey))
}

/** The envelope of an EVM item's transaction, named by the first byte of the preimage the device read it from:
 * 0x02 is EIP-1559, 0x01 EIP-2930. */
@StringRes
internal fun envelopeOf(op: ScreenedOperation, chainKey: String): Int? {
    if (op.derivation != Derivation.DERIVED || !chainKey.startsWith(EVM_PREFIX)) return null
    return when (op.leadingByte) {
        EIP1559_TYPE -> R.string.signing_standard_eip1559
        EIP2930_TYPE -> R.string.signing_standard_eip2930
        else -> null
    }
}

/** What leaves the wallet, [raw] plus its [fee], both in [chainKey]'s smallest coin unit: MEDIUM below the
 * network's [smallTransferOf], HIGH at or above it. */
internal fun coinRisk(chainKey: String, raw: String, fee: String?): SigningRisk {
    val decimals = coinDecimalsOf(chainKey) ?: return SigningRisk.UNKNOWN
    if (!isDigits(raw)) return SigningRisk.UNKNOWN
    val line = smallTransferOf(chainKey)
    val amount = BigDecimal(raw).movePointLeft(decimals)
    if (amount >= line) return SigningRisk.HIGH
    if (fee == null || !isDigits(fee)) return SigningRisk.UNKNOWN
    return if (amount.add(BigDecimal(fee).movePointLeft(decimals)) < line) SigningRisk.MEDIUM else SigningRisk.HIGH
}

// The most an item may pay in fees, in its coin's smallest unit, as its family's screen shows it: the fee cap on EVM
// and Solana, the gas budget on Sui. Null when the device does not read it: a Sui budget of 0 (the screen's word for an
// absent one), TRON (its fee limit covers neither the bandwidth burn nor a new account's activation fee) and any other.
private fun feeOf(op: ScreenedOperation, chainKey: String): String? = when {
    chainKey.startsWith(EVM_PREFIX) || chainKey.startsWith(SOLANA_PREFIX) -> op.feeCap
    chainKey.startsWith(SUI_PREFIX) -> op.gasLimit.takeIf { it > 0 }?.toString()
    else -> null
}

/** The base-coin amount under which a send is MEDIUM: by the coin's ticker, else [SMALL_TRANSFER_DEFAULT]. */
internal fun smallTransferOf(chainKey: String): BigDecimal =
    DeviceChains.tickerOf(chainKey)?.let { SMALL_TRANSFER[it] } ?: SMALL_TRANSFER_DEFAULT

// Bitcoin and ether are worth more per unit than most base coins, so their lines sit lower.
private val SMALL_TRANSFER: Map<String, BigDecimal> = mapOf(
    "BTC" to BigDecimal("0.001"),
    "ETH" to BigDecimal("0.01"),
)
private val SMALL_TRANSFER_DEFAULT = BigDecimal("0.1")

/** What an allowance of zero does to its spender's right, as far as the device can tell; NONE for any other item. */
enum class ZeroAllowance { NONE, REVOKES, UNSURE }

// An allowance item of exactly zero, unbounded by no finding, that moves no base coin: it only takes a right away.
internal fun ScreenedOperation.zeroAllowance(chainKey: String): ZeroAllowance {
    val zero = kind == OperationKind.ALLOWANCE && amountUnit == AmountUnit.TOKEN && isDigits(amount) && amount.all { it == '0' } &&
        !unlimited(this) && isDigits(nativeValue) && nativeValue.all { it == '0' }
    return when {
        !zero -> ZeroAllowance.NONE
        // Solana's approve sets the delegated amount, so zero leaves the delegate nothing. An EVM or TRON zero
        // may be an increaseAllowance, which ends nothing, and any other family's zero is not known to revoke.
        chainKey.startsWith(SOLANA_PREFIX) -> ZeroAllowance.REVOKES
        else -> ZeroAllowance.UNSURE
    }
}

// What a zero allowance says through [finding]: only its own spender's allowance finding, not a grant another call carries.
internal fun ScreenedOperation.zeroAllowanceOf(finding: Finding, chainKey: String): ZeroAllowance =
    if (finding.code == Code.ALLOWANCE && finding.subject == spender) zeroAllowance(chainKey) else ZeroAllowance.NONE

// An unbounded allowance, or one of a stated amount above zero. With neither, the bytes do not say (a
// setApprovalForAll that withdraws names no amount, like some grants).
private fun grants(op: ScreenedOperation): Boolean =
    unlimited(op) || (op.amountUnit == AmountUnit.TOKEN && isDigits(op.amount) && op.amount.any { it != '0' })

/** How far one finding lifts the risk: not at all for a code that a plain send or a revocation carries; to HIGH
 * for one that drains with nothing leaving at signing time; to UNKNOWN for every other, a code added later
 * included. */
internal fun liftOf(finding: Finding): SigningRisk = when (finding.code) {
    Code.KNOWN_GOOD_CONTRACT, Code.UNVERIFIED_CONTRACT, Code.ALLOWANCE -> SigningRisk.LOW
    Code.UNNAMED_TOKEN -> if (finding.severity == Severity.NOTE) SigningRisk.LOW else SigningRisk.UNKNOWN
    Code.SIGNATURE_NEVER_EXPIRES, Code.CONTROL_HANDED_OVER, Code.ACCOUNT_CLOSED_TO_OTHER -> SigningRisk.HIGH
    else -> SigningRisk.UNKNOWN
}

/** Whether the device found [op] an allowance with no upper limit. The finding is the one rule: the threshold is the
 * core's, per standard, and no screen compares the figure itself. */
internal fun unlimited(op: ScreenedOperation): Boolean = op.findings.any { it.code == Code.UNLIMITED_ALLOWANCE }

private fun isDigits(s: String): Boolean = s.isNotEmpty() && s.all { it in '0'..'9' }

// The token standard a token transfer's call follows on a family that has exactly one: ERC-20's ABI on EVM, TRC-20's on TRON.
@StringRes
private fun tokenStandardOf(chainKey: String): Int? = when {
    chainKey.startsWith(EVM_PREFIX) -> R.string.signing_standard_erc20
    chainKey.startsWith(TRON_PREFIX) -> R.string.signing_standard_trc20
    else -> null
}

private const val EIP191_KIND = "eip191"
private const val EIP1559_TYPE = 0x02
private const val EIP2930_TYPE = 0x01
internal const val EVM_PREFIX = "nt:evm:"
private const val TRON_PREFIX = "nt:tron:"
private const val SOLANA_PREFIX = "nt:solana:"
private const val TON_PREFIX = "nt:ton:"
private const val SUI_PREFIX = "nt:sui:"
