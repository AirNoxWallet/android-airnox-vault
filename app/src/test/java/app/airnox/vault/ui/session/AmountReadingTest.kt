package app.airnox.vault.ui.session

import app.airnox.vault.R
import app.airnox.vault.chain.PINNED_CHAIN_TICKERS
import app.airnox.vault.chain.PINNED_TOKENS
import app.airnox.vault.chain.TokenName
import app.airnox.vault.chain.TokenNames
import app.airnox.vault.text.ProtocolText
import app.airnox.vault.text.UiMessage
import app.airnox.vault.transport.SapSession
import app.airnox.vault.transport.SapSession.ScreenedOperation
import app.airnox.vault.transport.SapSession.ScreenedOperation.AmountUnit
import app.airnox.vault.transport.SapSession.ScreenedOperation.OperationKind
import app.airnox.vault.ui.address.DeviceChains
import app.airnox.vault.ui.journal.readingOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The one rule that names and scales an amount: a token's symbol and scale only off its contract on its own
 * network's verified list, a coin's ticker off its network, and the raw figure kept whole beside either. */
class AmountReadingTest {

    private val evm = "nt:evm:ci:1"
    private val usdc = "0xA0b86991c6218b36c1d19D4a2e9Eb0cE3606eB48"
    private val solUsdc = "EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v"
    private val tronUsdt = "TR7NHqjeKQxGTCi8q8ZY4pL8otSzgjLj6t"
    private val uint256Max = "115792089237316195423570985008687907853269984665640564039457584007913129639935"

    private fun token(raw: String, contract: String?, chainKey: String = evm, stated: Int = -1) =
        readAmount(chainKey, AmountUnit.TOKEN, raw, stated, contract)

    private fun coin(raw: String, chainKey: String) = readAmount(chainKey, AmountUnit.NATIVE, raw)

    private fun named(figure: String, name: String) = UiMessage.of(R.string.amount_named, ProtocolText.of(figure), ProtocolText.of(name))

    private val max256 = "115792089237316195423570985008687907853269984665640564039457584007913129639935"

    private fun allowance(
        amount: String,
        token: String,
        unlimited: Boolean,
        kind: OperationKind = OperationKind.ALLOWANCE,
        decimals: Int = -1,
    ) = ScreenedOperation(
        derivationCode = 1, kindCode = kind.ordinal, counterparty = token, recipient = "r", spender = "s",
        amount = amount, amountUnitCode = AmountUnit.TOKEN.ordinal, amountDecimals = decimals, nativeValue = "0", gasLimit = 0L,
        findingCodes = if (unlimited) intArrayOf(ScreenedOperation.Code.UNLIMITED_ALLOWANCE.ordinal) else IntArray(0),
        findingSeverities = if (unlimited) intArrayOf(ScreenedOperation.Severity.MUST_ACKNOWLEDGE.ordinal) else IntArray(0),
        findingSubjects = if (unlimited) arrayOf("s") else emptyArray(),
    )

    @Test
    fun `an unlimited allowance says so with the token's name, and keeps its raw figure whole beside it`() {
        val named = UiMessage.of(R.string.signing_amount_unlimited_named, ProtocolText.of("USDC"))
        // A Permit2 allowance ends at uint160: the device's finding says unlimited, not the figure.
        for (max in listOf(max256, "1461501637330902918203684832716283019655932542975")) {
            assertEquals(
                AmountRows(named, UiMessage.of(R.string.amount_raw_units, ProtocolText.of(max))),
                amountRows(allowance(max, usdc, unlimited = true), evm),
            )
        }
    }

    @Test
    fun `an unlimited allowance of a token the device does not know carries no name`() {
        val unknown = "0x1111111111111111111111111111111111111111"
        assertEquals(
            AmountRows(
                UiMessage.of(R.string.signing_amount_unlimited),
                UiMessage.of(R.string.signing_amount_token_unscaled, ProtocolText.of(max256)),
            ),
            amountRows(allowance(max256, unknown, unlimited = true), evm),
        )
        val u64 = "18446744073709551615" // an SPL approve that states its scale
        assertEquals(
            AmountRows(UiMessage.of(R.string.signing_amount_unlimited), UiMessage.of(R.string.amount_raw_units, ProtocolText.of(u64))),
            amountRows(allowance(u64, "unlistedMint", unlimited = true, decimals = 6), "nt:solana:ci:mainnet"),
        )
    }

    @Test
    fun `only the device's finding makes an amount unlimited, and only an allowance's`() {
        // The largest figure with no finding stays a figure; a swap beside an unlimited grant keeps its own amount.
        for (op in listOf(
            allowance(max256, usdc, unlimited = false),
            allowance("12500000", usdc, unlimited = true, kind = OperationKind.SWAP),
            allowance("12500000", usdc, unlimited = true, kind = OperationKind.TOKEN_TRANSFER),
        )) {
            val reading = readAmount(evm, op.amountUnit, op.amount, token = amountTokenOf(op))!!
            assertEquals(AmountRows(reading.line()), amountRows(op, evm))
        }
    }

    @Test
    fun `a coin's row, a send of everything and no amount read as they are`() {
        fun coin(amount: String, unit: AmountUnit) = ScreenedOperation(
            derivationCode = 1, kindCode = OperationKind.NATIVE_TRANSFER.ordinal, counterparty = "", recipient = "r", spender = "",
            amount = amount, amountUnitCode = unit.ordinal, nativeValue = "0", gasLimit = 0L,
            findingCodes = IntArray(0), findingSeverities = IntArray(0), findingSubjects = emptyArray(),
        )
        assertEquals(AmountRows(named("0.5", "ETH")), amountRows(coin("500000000000000000", AmountUnit.NATIVE), evm))
        assertEquals(
            AmountRows(UiMessage.of(R.string.signing_amount_lamports, named("0.5", "SOL"), ProtocolText.of("500000000"))),
            amountRows(coin("500000000", AmountUnit.NATIVE), "nt:solana:ci:mainnet"),
        )
        assertEquals(AmountRows(UiMessage.of(R.string.signing_amount_native_all)), amountRows(coin("", AmountUnit.NATIVE_ALL), "nt:ton:ci:mainnet"))
        assertEquals(null, amountRows(coin("", AmountUnit.NONE), evm))
    }

    private fun op(kind: OperationKind, counterparty: String) = ScreenedOperation(
        derivationCode = 1, kindCode = kind.ordinal, counterparty = counterparty, recipient = "r", spender = "s",
        amount = "1", amountUnitCode = AmountUnit.TOKEN.ordinal, nativeValue = "0", gasLimit = 0L,
        findingCodes = IntArray(0), findingSeverities = IntArray(0), findingSubjects = emptyArray(),
    )

    @Test
    fun `a verified contract is scaled and named, in its checksum spelling and in lower case`() {
        for (spelled in listOf(usdc, usdc.lowercase())) {
            assertEquals(spelled, AmountReading("12500000", "12.5", "USDC", RawUnit.SMALLEST), token("12500000", spelled))
        }
    }

    @Test
    fun `a lookalike contract is neither named nor scaled`() {
        val lookalike = usdc.dropLast(1) + "9"
        assertEquals(AmountReading("12500000", null, null, RawUnit.SMALLEST), token("12500000", lookalike))
        assertEquals(AmountReading("12500000", null, null, RawUnit.SMALLEST), token("12500000", null))
    }

    @Test
    fun `a verified contract on another network is not named`() {
        assertEquals(AmountReading("12500000", null, null, RawUnit.SMALLEST), token("12500000", usdc, "nt:evm:ci:56"))
        assertEquals(AmountReading("12500000", null, null, RawUnit.SMALLEST), token("12500000", usdc, "nt:evm:ci:424242"))
        assertEquals(AmountReading("12500000", null, null, RawUnit.SMALLEST), token("12500000", solUsdc, "nt:tron:ci:mainnet"))
    }

    @Test
    fun `a Solana mint and a Tron contract compare with case`() {
        assertEquals("USDC", token("1", solUsdc, "nt:solana:ci:mainnet")?.name)
        assertEquals("USDT", token("1", tronUsdt, "nt:tron:ci:mainnet")?.name)
        assertNull(token("1", solUsdc.lowercase(), "nt:solana:ci:mainnet")?.name)
        assertNull(token("1", solUsdc.uppercase(), "nt:solana:ci:mainnet")?.name)
        assertNull(token("1", tronUsdt.lowercase(), "nt:tron:ci:mainnet")?.name)
        assertNull(token("1", tronUsdt, "nt:solana:ci:mainnet")?.figure)
    }

    @Test
    fun `each scale reads exactly, with no exponent and no grouping`() {
        assertEquals("123.45", token("12345", "0x056Fd409E1d7A124BD7017459dFEa2F387b6d5Cd")?.figure) // GUSD, 2
        assertEquals("GUSD", token("12345", "0x056Fd409E1d7A124BD7017459dFEa2F387b6d5Cd")?.name)
        assertEquals("1234567.89", token("1234567890000", usdc)?.figure) // 6
        assertEquals("1.5", token("150000000", "0x2260FAC5E5542a773Aa44fBCfeDf7C193bc2C599")?.figure) // WBTC, 8
        val cvx = "0x4e3FBD56CD56c3e72c1403e103b45Db9da5B9D2B" // 18
        assertEquals("0.000000000000000001", token("1", cvx)?.figure)
        assertEquals("1000000", token("1000000000000000000000000", cvx)?.figure)
        assertEquals(AmountReading("100", "100", null, RawUnit.SMALLEST), token("100", null, stated = 0))
        assertEquals("0", token("0", usdc)?.figure)
    }

    @Test
    fun `a zero reads 0 at any scale, as the phone's runtime reads it`() {
        assertEquals(AmountReading("0", "0", "USDC", RawUnit.SMALLEST), token("0", usdc))
        assertEquals(AmountReading("000", "0", "ETH", RawUnit.WEI), coin("000", evm))
        for (decimals in listOf(0, 2, 6, 9, 18)) assertEquals("$decimals", "0", scaled("0", decimals))
        assertEquals("0", scaled("0000000", 6))
        assertEquals("1", scaled("1000000", 6))
        assertEquals("10", scaled("10000000", 6))
        assertEquals("0.1", scaled("100000", 6))
    }

    @Test
    fun `leading zeros scale away in the figure and stay in the raw figure`() {
        val reading = token("000123", usdc)!!
        assertEquals(AmountReading("000123", "0.000123", "USDC", RawUnit.SMALLEST), reading)
        assertEquals(UiMessage.of(R.string.signing_amount_token_scaled, named("0.000123", "USDC"), ProtocolText.of("000123")), reading.line())
        assertEquals(UiMessage.of(R.string.amount_raw_units, ProtocolText.of("000123")), reading.rawLine())
    }

    @Test
    fun `a 64-digit and a uint256 figure read to their last digit, the raw figure unchanged`() {
        val long = "1234567890".repeat(6) + "1234"
        assertEquals(64, long.length)
        assertEquals(AmountReading(long, long.dropLast(6) + "." + long.takeLast(6), "USDC", RawUnit.SMALLEST), token(long, usdc))
        val max = token(uint256Max, usdc)
        assertEquals(uint256Max, max?.raw)
        assertEquals("115792089237316195423570985008687907853269984665640564039457584007913129.639935", max?.figure)
        assertEquals("115792089237316195423570985008687907853269984665640564039457584007913129639935", max?.figure?.replace(".", ""))
    }

    @Test
    fun `a stated scale the list does not share is used, and names nothing`() {
        assertEquals(AmountReading("12500000", "0.0125", null, RawUnit.SMALLEST), token("12500000", usdc, stated = 9))
        assertEquals(AmountReading("12500000", "12.5", "USDC", RawUnit.SMALLEST), token("12500000", usdc, stated = 6))
        assertEquals(
            AmountReading("10000000", "10", null, RawUnit.SMALLEST),
            token("10000000", "So11111111111111111111111111111111111111112x", "nt:solana:ci:mainnet", stated = 6),
        )
    }

    @Test
    fun `only a transfer or an allowance counts its amount in its counterparty`() {
        val counted = setOf(OperationKind.TOKEN_TRANSFER, OperationKind.ALLOWANCE)
        for (kind in OperationKind.entries) {
            assertEquals(kind.name, if (kind in counted) usdc else null, amountTokenOf(op(kind, usdc)))
        }
        assertNull(amountTokenOf(op(OperationKind.TOKEN_TRANSFER, "")))
    }

    /** Every Permit2 contract the core names: the canonical one, PancakeSwap's and Mantle's. */
    private val permit2Contracts = listOf(
        "0x000000000022D473030F116dDEE9F6B43aC78BA3",
        "0x31c2F6fcFf4F8759b3Bd5Bf0e1084A055615c768",
        "0x5d6b0f5335ec95cD2aB7E52f2A0750dd86502435",
    )

    @Test
    fun `a Permit2 contract never names an amount, even on a list that holds it`() {
        // Permit2's calls are a transfer or an allowance whose counterparty is Permit2 itself, not the amount's token.
        val listed = { key: String, contract: String -> TokenName(key, contract, "LISTED", 6) }
        fun read(contract: String, stated: Int = -1) =
            readAmount(evm, AmountUnit.TOKEN, "1000000000000", stated, contract, nameOf = listed)
        assertEquals("the list names any other contract", "LISTED", read(usdc)?.name)
        for (permit2 in permit2Contracts) {
            for (spelling in listOf(permit2, permit2.lowercase(), "0x" + permit2.drop(2).uppercase())) {
                assertEquals(spelling, AmountReading("1000000000000", null, null, RawUnit.SMALLEST), read(spelling))
                assertNull(spelling, read(spelling, stated = 6)?.name)
            }
        }
    }

    @Test
    fun `no Permit2 contract is on a network's list, so a Permit2 transfer or allowance is never named`() {
        val evmKeys = PINNED_TOKENS.map { it.chainKey }.filter { it.startsWith("nt:evm:") }.toSet()
        assertTrue("the list holds EVM networks", evmKeys.size > 1)
        for (key in evmKeys) {
            for (permit2 in permit2Contracts) {
                assertNull("$key $permit2", TokenNames.of(key, permit2))
                for (kind in listOf(OperationKind.TOKEN_TRANSFER, OperationKind.ALLOWANCE)) {
                    val reading = token("1000000000000", amountTokenOf(op(kind, permit2)), key)
                    assertEquals("$key $kind $permit2", AmountReading("1000000000000", null, null, RawUnit.SMALLEST), reading)
                }
            }
        }
    }

    @Test
    fun `a figure that is not plain ASCII digits is shown as given, unscaled and unnamed`() {
        for (raw in listOf("123…", "1e18", "-5", " 5", "5 ", "５", "0x10", "1.5")) {
            assertEquals(raw, AmountReading(raw, null, null, null), token(raw, usdc))
            assertEquals(raw, AmountReading(raw, null, null, null), coin(raw, evm))
        }
        assertEquals(AmountReading("", null, null, null), token("", usdc))
    }

    @Test
    fun `a native amount carries its network's ticker, at its own family's scale`() {
        val g = "1000000000"
        assertEquals(AmountReading(g, "0.000000001", "ETH", RawUnit.WEI), coin(g, evm))
        assertEquals(AmountReading(g, "1", "SOL", RawUnit.LAMPORTS), coin(g, "nt:solana:ci:mainnet"))
        assertEquals(AmountReading(g, "1", "SUI", RawUnit.MIST), coin(g, "nt:sui:ci:mainnet"))
        assertEquals(AmountReading(g, "1000", "TRX", RawUnit.SUN), coin(g, "nt:tron:ci:mainnet"))
        assertEquals(AmountReading(g, "1", "TON", RawUnit.NANOTONS), coin(g, "nt:ton:ci:mainnet"))
        assertEquals(AmountReading(g, "10", "BTC", RawUnit.SAT), coin(g, "nt:bitcoin:ci:bitcoin"))
        assertEquals(AmountReading(g, "0.000000001", "BNB", RawUnit.WEI), coin(g, "nt:evm:ci:56"))
        assertEquals(AmountReading(g, "0.000000001", "ETH", RawUnit.WEI), coin(g, "nt:evm:ci:11155111"))
        assertEquals(AmountReading(g, "0.000000001", null, RawUnit.WEI), coin(g, "nt:evm:ci:424242"))
        assertEquals(AmountReading(g, null, null, null), coin(g, "nt:cosmos:ci:hub"))
        assertNull(readAmount(evm, AmountUnit.NATIVE_ALL, g))
        assertNull(readAmount(evm, AmountUnit.NONE, g))
    }

    @Test
    fun `the row, the head and the raw line place each value isolated`() {
        val verified = token("12500000", usdc)!!
        assertEquals(named("12.5", "USDC"), verified.head())
        assertEquals(UiMessage.of(R.string.signing_amount_token_scaled, named("12.5", "USDC"), ProtocolText.of("12500000")), verified.line())
        assertEquals(UiMessage.of(R.string.amount_raw_units, ProtocolText.of("12500000")), verified.rawLine())

        val unknown = token("250000", null)!!
        assertEquals(UiMessage.of(R.string.signing_amount_token_unscaled, ProtocolText.of("250000")), unknown.line())
        assertEquals(UiMessage.Verbatim(ProtocolText.of("250000")), unknown.head())
        assertNull(unknown.rawLine())

        val stated = token("10000000", null, stated = 6)!!
        val bare = UiMessage.Verbatim(ProtocolText.of("10"))
        assertEquals(UiMessage.of(R.string.signing_amount_token_scaled, bare, ProtocolText.of("10000000")), stated.line())
        assertEquals(bare, stated.head())

        val eth = coin("500000000000000000", evm)!!
        assertEquals(UiMessage.of(R.string.signing_amount_wei, named("0.5", "ETH"), ProtocolText.of("500000000000000000")), eth.line())
        assertEquals(UiMessage.of(R.string.amount_raw_wei, ProtocolText.of("500000000000000000")), eth.rawLine())
        assertEquals(
            UiMessage.of(R.string.signing_amount_sat, named("0.005", "BTC"), ProtocolText.of("500000")),
            coin("500000", "nt:bitcoin:ci:bitcoin")!!.line(),
        )
        val unticked = coin("500000000000000000", "nt:evm:ci:424242")!!
        assertEquals(UiMessage.of(R.string.signing_amount_wei, UiMessage.Verbatim(ProtocolText.of("0.5")), ProtocolText.of("500000000000000000")), unticked.line())

        val rawOnly = coin("7", "nt:cosmos:ci:hub")!!
        assertEquals(UiMessage.Verbatim(ProtocolText.of("7")), rawOnly.line())
        assertEquals(rawOnly.line(), rawOnly.head())
        assertNull(rawOnly.rawLine())
    }

    @Test
    fun `every coin with a ticker has a scale, and a name without a figure is never shown`() {
        // Over every built-in chain and the roster: no network this build names but cannot scale.
        (PINNED_CHAIN_TICKERS.keys + DeviceChains.ROSTER.map { it.chain.key() }).forEach { network ->
            val reading = coin("1500", network)!!
            assertNotNull("$network: named here but not scaled", reading.figure)
            assertEquals(network, DeviceChains.tickerOf(network), reading.name)
        }
        // Were one added, its name would still not reach the row: with no figure the raw figure stands alone.
        val nameless = UiMessage.Verbatim(ProtocolText.of("7"))
        val unscaled = AmountReading("7", null, "ATOM", null)
        assertEquals(nameless, unscaled.head())
        assertEquals(nameless, unscaled.line())
        assertNull(unscaled.rawLine())
    }

    @Test
    fun `each unit places its raw figure in its own words`() {
        val words = RawUnit.entries.map { it.line } + RawUnit.entries.map { it.raw }
        assertEquals(words.size, words.toSet().size)
        assertEquals(R.string.signing_amount_lamports, RawUnit.LAMPORTS.line)
        assertEquals(R.string.amount_raw_nanotons, RawUnit.NANOTONS.raw)
    }

    @Test
    fun `the journal reads each item of a request exactly as the confirm screen reads it`() {
        val sol = "nt:solana:ci:mainnet"
        val payee = "0x71C7656EC7ab88b098defB751B7401B5f6d8976F"
        fun item(kind: OperationKind, unit: AmountUnit, amount: String, counterparty: String, decimals: Int = -1) = ScreenedOperation(
            derivationCode = 1, kindCode = kind.ordinal, counterparty = counterparty, recipient = payee, spender = "",
            amount = amount, amountUnitCode = unit.ordinal, amountDecimals = decimals, nativeValue = "0", gasLimit = 0L,
            findingCodes = IntArray(0), findingSeverities = IntArray(0), findingSubjects = emptyArray(),
        )
        val cases = listOf(
            Triple("a verified transfer", evm, item(OperationKind.TOKEN_TRANSFER, AmountUnit.TOKEN, "12500000", usdc)),
            Triple("in lower case", evm, item(OperationKind.TOKEN_TRANSFER, AmountUnit.TOKEN, "12500000", usdc.lowercase())),
            Triple("a lookalike", evm, item(OperationKind.TOKEN_TRANSFER, AmountUnit.TOKEN, "12500000", payee)),
            Triple("another network", "nt:evm:ci:56", item(OperationKind.TOKEN_TRANSFER, AmountUnit.TOKEN, "12500000", usdc)),
            Triple("a stated scale the list shares", sol, item(OperationKind.TOKEN_TRANSFER, AmountUnit.TOKEN, "12500000", solUsdc, 6)),
            Triple("a stated scale it does not", sol, item(OperationKind.ALLOWANCE, AmountUnit.TOKEN, "12500000", solUsdc, 9)),
            Triple("a swap through a listed contract", evm, item(OperationKind.SWAP, AmountUnit.TOKEN, "12500000", usdc)),
            Triple("a uint256 allowance", evm, item(OperationKind.ALLOWANCE, AmountUnit.TOKEN, uint256Max, usdc)),
            Triple("a native send", evm, item(OperationKind.NATIVE_TRANSFER, AmountUnit.NATIVE, "500000000000000000", payee)),
            Triple("a native send on Solana", sol, item(OperationKind.NATIVE_TRANSFER, AmountUnit.NATIVE, "5000", payee)),
            Triple("a figure that is not digits", evm, item(OperationKind.TOKEN_TRANSFER, AmountUnit.TOKEN, "1e7", usdc)),
        ) + OperationKind.entries.flatMap { kind ->
            // Every kind, its token amount through a listed contract: a kind the screen names and the journal does not
            // (or the other way round) reads differently here, whichever side it was added to.
            listOf(
                Triple("$kind through a listed contract", evm, item(kind, AmountUnit.TOKEN, "12500000", usdc)),
                Triple("$kind with its scale stated", sol, item(kind, AmountUnit.TOKEN, "12500000", solUsdc, 6)),
            )
        }
        cases.forEach { (name, chainKey, op) ->
            val request = DeviceSignRequest.of(
                SapSession.PendingSignature(
                    1L, 1, "73c5da0a03d2d080", arrayOf("urn:mhda:$chainKey"), arrayOf(chainKey), arrayOf(ByteArray(32)),
                    arrayOf("evm-keccak256"), "", ByteArray(0), arrayOf(op), SapSession.ScreenedTransaction.EMPTY,
                ),
            )
            val record = SessionJournal.summaryOf(request)
            val screen = readAmount(chainKey, op.amountUnit, op.amount, op.amountDecimals, amountTokenOf(op))
            assertNotNull(name, screen)
            assertEquals(name, screen, readingOf(record.items.single(), record))
        }
    }

    private fun rounded(figure: String?) = AmountReading("1", figure, "ETH", RawUnit.WEI).roundedUp()

    @Test
    fun `a fee past six significant digits is rounded up and marked, its raw figure kept`() {
        assertEquals(AmountReading("1", "0.0000210001", "ETH", RawUnit.WEI, approx = true), rounded("0.000021000000336"))
        assertEquals("0.123457", rounded("0.1234561").figure)
        assertEquals("0.123457", rounded("0.1234560001").figure)
        assertEquals("1234570", rounded("1234567").figure)
        assertEquals("10", rounded("9.999999").figure)
        assertTrue(rounded("9.999999").approx)
    }

    @Test
    fun `a fee of six significant digits or fewer is left exact and unmarked`() {
        for (figure in listOf("0.00042", "123456", "0.123456", "1000000", "0", "1")) {
            assertEquals(figure, AmountReading("1", figure, "ETH", RawUnit.WEI), rounded(figure))
        }
        assertEquals(AmountReading("1", null, "ETH", RawUnit.WEI), rounded(null))
        assertEquals(AmountReading("1", "1x", "ETH", RawUnit.WEI), rounded("1x"))
    }

    @Test
    fun `a rounded figure reads with its mark, before the raw figure`() {
        val reading = AmountReading("21000000336000", "0.0000210001", "ETH", RawUnit.WEI, approx = true)
        val head = UiMessage.of(R.string.amount_approx, named("0.0000210001", "ETH"))
        assertEquals(head, reading.head())
        assertEquals(UiMessage.of(R.string.signing_amount_wei, head, ProtocolText.of("21000000336000")), reading.line())
        assertEquals(named("0.0000210001", "ETH"), reading.copy(approx = false).head())
    }
}
