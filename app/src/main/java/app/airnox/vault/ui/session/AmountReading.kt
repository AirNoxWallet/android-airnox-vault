package app.airnox.vault.ui.session

import androidx.annotation.StringRes
import app.airnox.vault.R
import app.airnox.vault.chain.TokenName
import app.airnox.vault.chain.TokenNames
import app.airnox.vault.text.ProtocolText
import app.airnox.vault.text.UiMessage
import app.airnox.vault.transport.SapSession.ScreenedOperation
import app.airnox.vault.transport.SapSession.ScreenedOperation.AmountUnit
import app.airnox.vault.transport.SapSession.ScreenedOperation.OperationKind
import app.airnox.vault.ui.address.DeviceChains
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

/** The one rule that names and scales a derived amount. A token is named and scaled ONLY off its contract (or
 * mint) on its own network's verified list ([TokenNames]): the device never reads a symbol off the request, so a
 * desktop that calls a lookalike "USDC" names nothing here. */

/** The words a raw figure is counted in: beside its scaled figure ([line]), and alone ([raw]). */
internal enum class RawUnit(@StringRes val line: Int, @StringRes val raw: Int) {
    WEI(R.string.signing_amount_wei, R.string.amount_raw_wei),
    LAMPORTS(R.string.signing_amount_lamports, R.string.amount_raw_lamports),
    MIST(R.string.signing_amount_mist, R.string.amount_raw_mist),
    SUN(R.string.signing_amount_sun, R.string.amount_raw_sun),
    NANOTONS(R.string.signing_amount_nanotons, R.string.amount_raw_nanotons),
    SAT(R.string.signing_amount_sat, R.string.amount_raw_sat),
    SMALLEST(R.string.signing_amount_token_scaled, R.string.amount_raw_units),
}

/** One derived amount as the device reads it: [raw] in smallest units, never cut; [figure] at its scale, null when
 * no scale is known; [name] the verified token's. */
internal data class AmountReading(
    val raw: String,
    val figure: String?,
    val name: String?,
    val unit: RawUnit?,
    val approx: Boolean = false,
)

/** Reads [raw], an amount of [unit] (NATIVE or TOKEN; null for any other) on [chainKey]'s network. [statedDecimals] is
 * the scale the signed bytes state, -1 for none; [token] the contract or mint the amount is counted in
 * ([amountTokenOf]), null for none, and never named when it is a Permit2 contract. [nameOf] is the verified list. */
internal fun readAmount(
    chainKey: String,
    unit: AmountUnit,
    raw: String,
    statedDecimals: Int = -1,
    token: String? = null,
    nameOf: (String, String) -> TokenName? = TokenNames::of,
): AmountReading? {
    if (unit != AmountUnit.NATIVE && unit != AmountUnit.TOKEN) return null
    if (raw.isEmpty() || !raw.all { it in '0'..'9' }) return AmountReading(raw, null, null, null)
    if (unit == AmountUnit.NATIVE) {
        val coin = coinUnitOf(chainKey) ?: return AmountReading(raw, null, null, null)
        return AmountReading(raw, scaled(raw, coin.first), DeviceChains.tickerOf(chainKey), coin.second)
    }
    val verified = token?.takeUnless { isPermit2(it) }?.let { nameOf(chainKey, it) }
        ?.takeIf { statedDecimals < 0 || statedDecimals == it.decimals }
    return when {
        verified != null -> AmountReading(raw, scaled(raw, verified.decimals), verified.symbol, RawUnit.SMALLEST)
        statedDecimals >= 0 -> AmountReading(raw, scaled(raw, statedDecimals), null, RawUnit.SMALLEST)
        else -> AmountReading(raw, null, null, RawUnit.SMALLEST)
    }
}

/** The Permit2 contracts the core names, in lower case: the canonical one, PancakeSwap's and Mantle's. */
private val PERMIT2_CONTRACTS = setOf(
    "0x000000000022d473030f116ddee9f6b43ac78ba3",
    "0x31c2f6fcff4f8759b3bd5bf0e1084a055615c768",
    "0x5d6b0f5335ec95cd2ab7e52f2a0750dd86502435",
)

/** Whether [contract] is a Permit2 contract, in any case. */
private fun isPermit2(contract: String): Boolean = contract.lowercase() in PERMIT2_CONTRACTS

/** Whether a token amount of [kind] is counted in the operation's counterparty: true for a token transfer and an
 * allowance. A Permit2 call counts its token argument instead, so [readAmount] never names its amount. */
internal fun countsInCounterparty(kind: OperationKind): Boolean =
    kind == OperationKind.TOKEN_TRANSFER || kind == OperationKind.ALLOWANCE

/** [op]'s counterparty, as the token its amount is counted in ([countsInCounterparty]); null for an empty one. */
internal fun amountTokenOf(op: ScreenedOperation): String? =
    op.counterparty.takeIf { it.isNotEmpty() && countsInCounterparty(op.kind) }

/** The amount alone: "12.5 USDC", the bare figure without a name, the raw figure without a scale; "≈" before a rounded one. */
internal fun AmountReading.head(): UiMessage {
    val head = when {
        figure == null -> UiMessage.Verbatim(ProtocolText.of(raw))
        name == null -> UiMessage.Verbatim(ProtocolText.of(figure))
        else -> UiMessage.of(R.string.amount_named, ProtocolText.of(figure), ProtocolText.of(name))
    }
    return if (approx) UiMessage.of(R.string.amount_approx, head) else head
}

/** This reading with its [AmountReading.figure] at most [FEE_DIGITS] significant digits, rounded UP so a fee is
 * never understated, and marked [AmountReading.approx] when that changed it. */
internal fun AmountReading.roundedUp(): AmountReading {
    val shown = figure ?: return this
    val exact = runCatching { BigDecimal(shown) }.getOrNull() ?: return this
    val up = exact.round(MathContext(FEE_DIGITS, RoundingMode.UP))
    if (up.compareTo(exact) == 0) return this
    val plain = up.toPlainString()
    // Cut off the text, not by stripTrailingZeros, which Android's runtime returns a zero from unchanged.
    val rounded = if ('.' in plain) plain.trimEnd('0').trimEnd('.') else plain
    return copy(figure = rounded, approx = true)
}

/** The most significant digits a fee is shown with. */
internal const val FEE_DIGITS = 6

/** The confirm row: [head] with the raw figure and its unit beside it ("12.5 USDC (12500000 smallest units)"); a
 * token with no scale says the device does not know it; a figure with no unit is [head]. */
internal fun AmountReading.line(): UiMessage = when {
    figure != null && unit != null -> UiMessage.of(unit.line, head(), ProtocolText.of(raw))
    unit == RawUnit.SMALLEST -> UiMessage.of(R.string.signing_amount_token_unscaled, ProtocolText.of(raw))
    else -> head()
}

/** What an Amount row says ([amount]), and the raw figure under it when the row does not carry it ([exact]), else null. */
internal data class AmountRows(val amount: UiMessage, val exact: UiMessage? = null)

/** The Amount of [op] on [chainKey]'s network, as [readAmount] reads it, with the raw figure beside every scaled one but
 * an EVM coin's. An [unlimited] allowance says that instead of a figure, with the token's verified name if it has one,
 * and its raw figure goes whole to [AmountRows.exact]. Null with no amount. */
internal fun amountRows(op: ScreenedOperation, chainKey: String): AmountRows? {
    // A send of everything: the transaction names no figure, the chain takes the fee out of what goes.
    if (op.amountUnit == AmountUnit.NATIVE_ALL) return AmountRows(UiMessage.of(R.string.signing_amount_native_all))
    val reading = readAmount(chainKey, op.amountUnit, op.amount, op.amountDecimals, amountTokenOf(op)) ?: return null
    if (op.kind == OperationKind.ALLOWANCE && op.amountUnit == AmountUnit.TOKEN && unlimited(op)) {
        val amount = if (reading.name == null) {
            UiMessage.of(R.string.signing_amount_unlimited)
        } else {
            UiMessage.of(R.string.signing_amount_unlimited_named, ProtocolText.of(reading.name))
        }
        return AmountRows(amount, reading.rawLine() ?: reading.line())
    }
    val wei = op.amountUnit == AmountUnit.NATIVE && chainKey.startsWith(EVM_PREFIX) && reading.figure != null
    return AmountRows(if (wei) reading.head() else reading.line())
}

/** The raw figure with its unit ("12500000 smallest units"), under a scaled [head]; null when [head] is the raw figure. */
internal fun AmountReading.rawLine(): UiMessage? =
    if (figure != null && unit != null) UiMessage.of(unit.raw, ProtocolText.of(raw)) else null

/** The scale [chainKey]'s coin is counted at, as [readAmount] scales it; null for a coin it has none for. */
internal fun coinDecimalsOf(chainKey: String): Int? = coinUnitOf(chainKey)?.first

// The coin's scale and unit on [chainKey]: its family's ([nativeUnitOf]), else Bitcoin's 8 in sat; null for neither.
private fun coinUnitOf(chainKey: String): Pair<Int, RawUnit>? {
    nativeUnitOf(chainKey)?.let { native -> return native.decimals to RawUnit.entries.first { it.line == native.template } }
    return if (chainKey.startsWith(BITCOIN_PREFIX)) 8 to RawUnit.SAT else null
}

private const val BITCOIN_PREFIX = "nt:bitcoin:"
