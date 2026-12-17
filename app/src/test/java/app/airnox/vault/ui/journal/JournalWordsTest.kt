package app.airnox.vault.ui.journal

import app.airnox.vault.R
import app.airnox.vault.chain.NetworkNames
import app.airnox.vault.chain.PINNED_CHAIN_TICKERS
import app.airnox.vault.journal.CUT_MARK
import app.airnox.vault.journal.DurableResult
import app.airnox.vault.journal.JournalEntry
import app.airnox.vault.journal.JournalField
import app.airnox.vault.journal.JournalGapReason
import app.airnox.vault.journal.JournalItem
import app.airnox.vault.journal.JournalKind
import app.airnox.vault.journal.JournalOutcome
import app.airnox.vault.journal.JournalRecord
import app.airnox.vault.text.ProtocolText
import app.airnox.vault.text.UiMessage
import app.airnox.vault.transport.SapSession
import app.airnox.vault.ui.components.middleTruncate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the journal screen says about an entry: every title is one of our resources, never a value standing in for
 * a sentence; the second line names the wallet and the desktop and marks a deleted wallet; the third line scales a
 * signature's amount by what the entry states; an entry's page ends how it ended and carries the broadcast report. */
class JournalWordsTest {

    private fun record(
        kind: JournalKind,
        outcome: JournalOutcome,
        texts: Map<JournalField, String> = emptyMap(),
        numbers: Map<JournalField, Long> = emptyMap(),
        items: List<JournalItem> = emptyList(),
    ) = JournalRecord.of(0L, kind, outcome, texts, numbers, items)

    private fun line(r: JournalRecord, greyed: Boolean = false, broadcast: JournalEntry? = null, peerName: String? = null) =
        JournalLine(JournalEntry(7L, r), greyed, 0L, broadcast, peerName)

    @Test
    fun everyKindAndOutcomeHasATitleOfOurOwnWords() {
        val titles = JournalKind.entries.flatMap { kind -> kind.outcomes.map { titleOf(record(kind, it)) } }
        assertTrue(titles.none { it is UiMessage.Verbatim })
        assertEquals(
            "a signature's titles are told apart",
            JournalKind.TX_SIGN.outcomes.size,
            JournalKind.TX_SIGN.outcomes.map { (titleOf(record(JournalKind.TX_SIGN, it)) as UiMessage.Words).id }.toSet().size,
        )
    }

    @Test
    fun aColdAndAHotMarkNameTheWalletAndAreToldApart() {
        val name = mapOf(JournalField.WALLET_NAME to "Main")
        assertEquals(
            UiMessage.of(R.string.journal_wallet_marked_cold, "Main"),
            titleOf(record(JournalKind.WALLET_MARK, JournalOutcome.MARKED_COLD, name)),
        )
        assertEquals(
            UiMessage.of(R.string.journal_wallet_marked_hot, "Main"),
            titleOf(record(JournalKind.WALLET_MARK, JournalOutcome.MARKED_HOT, name)),
        )
    }

    @Test
    fun aSignaturesTitleNamesItsNetwork() {
        val r = record(JournalKind.TX_SIGN, JournalOutcome.SIGNED, mapOf(JournalField.NETWORK_TITLE to "Ethereum"))
        assertEquals(UiMessage.of(R.string.journal_tx_signed, ProtocolText.caption("Ethereum")), titleOf(r))
        val m = record(JournalKind.MSG_SIGN, JournalOutcome.SIGNED, mapOf(JournalField.NETWORK_TITLE to "Ethereum"))
        assertEquals(UiMessage.of(R.string.journal_msg_signed, ProtocolText.caption("Ethereum")), titleOf(m))
        val keyed = record(JournalKind.TX_SIGN, JournalOutcome.DECLINED, mapOf(JournalField.NETWORK to "nt:x"))
        assertEquals(UiMessage.of(R.string.journal_tx_declined, ProtocolText.of("?")), titleOf(keyed))
    }

    @Test
    fun aRecordedKeyIsNamedTodayAndTheRecordedTitleOnlyStandsInForAMissingKey() {
        // A row an older build wrote with the raw key as its title reads with the dictionary's name.
        val bsc = mapOf(JournalField.NETWORK to "nt:evm:ci:56", JournalField.NETWORK_TITLE to "nt:evm:ci:56")
        val r = record(JournalKind.TX_SIGN, JournalOutcome.SIGNED, bsc)
        assertEquals(UiMessage.of(R.string.journal_tx_signed, ProtocolText.caption("BNB Smart Chain")), titleOf(r))
        val network = JournalDetailRow(R.string.journal_field_network, JournalValue.Words(UiMessage.Verbatim(ProtocolText.caption("BNB Smart Chain"))))
        assertTrue(network in detailOf(line(r)).rows)
        val renamed = mapOf(JournalField.NETWORK to "nt:tron:ci:mainnet", JournalField.NETWORK_TITLE to "Tron")
        assertEquals(
            UiMessage.of(R.string.journal_address_verified, ProtocolText.caption("TRON")),
            titleOf(record(JournalKind.ADDRESS_VERIFY, JournalOutcome.CONFIRMED, renamed)),
        )
        val unnamed = mapOf(JournalField.NETWORK to "nt:evm:ci:999999991", JournalField.NETWORK_TITLE to "Devnet")
        assertEquals(
            UiMessage.of(R.string.journal_tx_signed, ProtocolText.of("evm / 999999991")),
            titleOf(record(JournalKind.TX_SIGN, JournalOutcome.SIGNED, unnamed)),
        )
        // An entry that recorded no title has no network row on its page; its title names the key alone.
        val keyOnly = record(JournalKind.TX_SIGN, JournalOutcome.SIGNED, mapOf(JournalField.NETWORK to "nt:evm:ci:56"))
        assertEquals(UiMessage.of(R.string.journal_tx_signed, ProtocolText.caption("BNB Smart Chain")), titleOf(keyOnly))
        assertTrue(detailOf(line(keyOnly)).rows.none { it.label == R.string.journal_field_network })
    }

    @Test
    fun aRefusedPairingNamesNoDesktop() {
        val r = record(JournalKind.PAIR, JournalOutcome.SAS_REFUSED, numbers = mapOf(JournalField.TRANSPORT to 1L))
        assertEquals(UiMessage.of(R.string.journal_pair_refused), titleOf(r))
        assertEquals(UiMessage.of(R.string.journal_over_ble), subtitleOf(line(r)))
    }

    @Test
    fun theGapAndTheLockoutCountWithPlurals() {
        val gap = record(
            JournalKind.JOURNAL_GAP, JournalOutcome.LOST,
            numbers = mapOf(JournalField.GAP_REASON to JournalGapReason.NOT_RECORDED.code, JournalField.COUNT to 3L),
        )
        assertEquals(UiMessage.counted(R.plurals.journal_gap, 3), titleOf(gap))
        val lost = record(JournalKind.JOURNAL_GAP, JournalOutcome.LOST, numbers = mapOf(JournalField.GAP_REASON to 1L))
        assertEquals(UiMessage.of(R.string.journal_gap_key_lost), titleOf(lost))
        val lockout = record(
            JournalKind.UNLOCK_LOCKOUT, JournalOutcome.LOCKED_OUT,
            numbers = mapOf(JournalField.FAILURES to 5L, JournalField.WAIT_MS to 300_000L),
        )
        assertEquals(UiMessage.counted(R.plurals.journal_lockout, 5, 5, ProtocolText.of("5:00")), titleOf(lockout))
    }

    @Test
    fun theSecondLineNamesTheWalletAndTheDesktopAndMarksADeletedWallet() {
        val r = record(
            JournalKind.TX_SIGN, JournalOutcome.DECLINED,
            mapOf(JournalField.WALLET_NAME to "Main", JournalField.PEER_NAME to "Office"),
        )
        assertEquals(
            UiMessage.of(R.string.journal_line_pair, UiMessage.Verbatim("Main"), UiMessage.Verbatim("Office")),
            subtitleOf(line(r)),
        )
        assertEquals(
            UiMessage.of(R.string.journal_line_pair, UiMessage.of(R.string.journal_wallet_deleted_mark, "Main"), UiMessage.Verbatim("Office")),
            subtitleOf(line(r, greyed = true)),
        )
        assertEquals(JournalRole.NEUTRAL, roleOf(line(r, greyed = true)))
        assertEquals(JournalRole.DANGER, roleOf(line(r)))
    }

    @Test
    fun theThirdLineScalesTheAmountByWhatTheEntryStates() {
        fun signed(unit: String, amount: String, network: String = "nt:evm:1") = record(
            JournalKind.TX_SIGN, JournalOutcome.SIGNED,
            items = listOf(
                JournalItem(
                    mapOf(
                        JournalField.NETWORK to network, JournalField.TO to "0x71C7656EC7ab88b098defB751B7401B5f6d8976F",
                        JournalField.AMOUNT to amount, JournalField.UNIT to unit,
                    ),
                ),
            ),
        )
        val to = ProtocolText.of(middleTruncate("0x71C7656EC7ab88b098defB751B7401B5f6d8976F"))
        val native = amountLineOf(signed("native", "250000000000000000"))
        assertEquals(R.string.journal_line_amount, (native as UiMessage.Words).id)
        assertEquals(shown("0.25"), native.args[0])
        assertEquals(
            UiMessage.of(R.string.journal_line_token, shown("1.5"), native.args[1]),
            amountLineOf(signed("token/6", "1500000")),
        )
        assertEquals(shown("1500000"), (amountLineOf(signed("token", "1500000")) as UiMessage.Words).args[0])
        assertEquals(shown("0.001"), (amountLineOf(signed("native", "100000", "nt:bitcoin:main")) as UiMessage.Words).args[0])
        assertNull(amountLineOf(record(JournalKind.WALLET_ADD, JournalOutcome.CREATED)))
        assertEquals(to, native.args[1])
    }

    @Test
    fun theFeeCapIsInTheCoinWithItsTickerAndTheNativeAmountToo() {
        fun rows(network: String, fee: String, unit: String = "native") = detailOf(
            line(
                record(
                    JournalKind.TX_SIGN, JournalOutcome.SIGNED,
                    items = listOf(
                        JournalItem(
                            mapOf(
                                JournalField.NETWORK to network, JournalField.AMOUNT to "1500000",
                                JournalField.UNIT to unit, JournalField.FEE to fee,
                            ),
                        ),
                    ),
                ),
            ),
        ).rows
        // The raw line aside: its own case pins it.
        fun fee(network: String, fee: String, unit: String = "native") =
            rows(network, fee, unit).single { it.label == R.string.journal_field_fee }.value.bare()
        fun coin(figure: String, ticker: String) =
            JournalValue.Figure(figure, namedHead(figure, ticker))
        assertEquals(coin("0.000021", "ETH"), fee("nt:evm:ci:1", "21000000000000"))
        assertEquals("a token's fee is still the coin's", coin("0.000021", "ETH"), fee("nt:evm:ci:1", "21000000000000", "token/6"))
        assertEquals("a test network's coin", coin("0.000021", "ETH"), fee("nt:evm:ci:11155111", "21000000000000"))
        assertEquals("each network its own coin", coin("0.000021", "BNB"), fee("nt:evm:ci:97", "21000000000000"))
        assertEquals("a mainnet off the roster, from the pinned manifest", coin("0.000021", "ETH"), fee("nt:evm:ci:8453", "21000000000000"))
        assertEquals(coin("0.000021", "POL"), fee("nt:evm:ci:137", "21000000000000"))
        assertEquals(coin("0.000005", "SOL"), fee("nt:solana:ci:mainnet", "5000"))
        assertEquals(coin("0.000015", "BTC"), fee("nt:bitcoin:ci:bitcoin", "1500"))
        assertEquals(
            "a network named nowhere: the scaled figure, which a long press copies, unnamed (its raw line names the unit)",
            JournalValue.Figure("0.000021", shown("0.000021")),
            fee("nt:evm:ci:424242", "21000000000000"),
        )
        assertEquals(
            "an unnamed bitcoin network counts in sat",
            JournalValue.Figure("0.000015", shown("0.000015")),
            fee("nt:bitcoin:ci:bitcoin_signet", "1500"),
        )
        assertEquals("a network with no scale here keeps the raw figure", JournalValue.Protocol("1500"), fee("nt:x", "1500"))
        fun amount(network: String, unit: String) =
            rows(network, "1", unit).single { it.label == R.string.journal_field_amount }.value.bare()
        assertEquals("a native amount in the coin", coin("0.0000000000015", "ETH"), amount("nt:evm:ci:1", "native"))
        assertEquals(
            "a token's amount is not the coin's, and is unnamed",
            JournalValue.Figure("1.5", shown("1.5")),
            amount("nt:evm:ci:1", "token/6"),
        )
    }

    @Test
    fun aBuiltInTokensAmountReadsScaledWithItsSymbol() {
        val usdt = "0xdAC17F958D2ee523a2206206994597C13D831ec7"
        val solUsdc = "EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v"
        val tronUsdt = "TR7NHqjeKQxGTCi8q8ZY4pL8otSzgjLj6t"
        val payee = "0x71C7656EC7ab88b098defB751B7401B5f6d8976F"
        fun signed(network: String?, contract: String?, unit: String, amount: String = "12500000") = record(
            JournalKind.TX_SIGN, JournalOutcome.SIGNED,
            texts = mapOf(JournalField.NETWORK to "nt:evm:ci:1"),
            items = listOf(
                JournalItem(
                    buildMap {
                        network?.let { put(JournalField.NETWORK, it) }
                        put(JournalField.TO, payee)
                        put(JournalField.AMOUNT, amount)
                        put(JournalField.UNIT, unit)
                        contract?.let { put(JournalField.CONTRACT, it) }
                    },
                ),
            ),
        )
        fun rows(r: JournalRecord) = detailOf(line(r)).rows
        fun page(r: JournalRecord) = rows(r).single { it.label == R.string.journal_field_amount }.value.bare()
        fun named(figure: String, symbol: String) =
            JournalValue.Figure(figure, namedHead(figure, symbol))
        val to = ProtocolText.of(middleTruncate(payee))
        val bare = JournalValue.Protocol("12500000")

        val erc20 = signed("nt:evm:ci:1", usdt, "token")
        assertEquals("the list's scale, which a long press copies, and its symbol", named("12.5", "USDT"), page(erc20))
        assertEquals(
            UiMessage.of(R.string.journal_line_amount, namedHead("12.5", "USDT"), to),
            amountLineOf(erc20),
        )
        assertEquals("an EVM contract without case", named("12.5", "USDT"), page(signed("nt:evm:ci:1", usdt.lowercase(), "token")))
        assertEquals("an EVM contract in capitals", named("12.5", "USDT"), page(signed("nt:evm:ci:1", "0x" + usdt.drop(2).uppercase(), "token")))
        assertEquals("the entry's network when the item names none", named("12.5", "USDT"), page(signed(null, usdt, "token")))
        assertEquals(
            "the contract row keeps what was recorded",
            JournalValue.Protocol(usdt.lowercase()),
            rows(signed("nt:evm:ci:1", usdt.lowercase(), "token")).single { it.label == R.string.journal_field_contract }.value,
        )

        assertEquals("a scale the signed bytes state and the list shares", named("12.5", "USDC"), page(signed("nt:solana:ci:mainnet", solUsdc, "token/6")))
        assertEquals(
            "a stated scale the list does not share: the stated figure, unnamed",
            JournalValue.Figure("0.0125", shown("0.0125")),
            page(signed("nt:solana:ci:mainnet", solUsdc, "token/9")),
        )
        assertEquals(
            UiMessage.of(R.string.journal_line_token, shown("0.0125"), to),
            amountLineOf(signed("nt:solana:ci:mainnet", solUsdc, "token/9")),
        )
        assertEquals("a stated scale that does not parse names nothing", JournalValue.Protocol("12500000"), page(signed("nt:solana:ci:mainnet", solUsdc, "token/x")))
        assertEquals(named("12.5", "USDT"), page(signed("nt:tron:ci:mainnet", tronUsdt, "token")))
        assertEquals("base58 compares exactly", bare, page(signed("nt:tron:ci:mainnet", tronUsdt.lowercase(), "token")))

        val dai = signed("nt:evm:ci:1", "0x6B175474E89094C44Da98b954EedeAC495271d0F", "token", "1500000000000000000")
        assertEquals("an 18-decimal token at its own scale", named("1.5", "DAI"), page(dai))
        assertEquals(UiMessage.of(R.string.journal_line_amount, namedHead("1.5", "DAI"), to), amountLineOf(dai))
        val wbtc = signed("nt:tron:ci:mainnet", "TYhWwKpw43ENFWBTGpzLHn3882f2au7SMi", "token", "150000000")
        assertEquals("an 8-decimal token at its own scale", named("1.5", "WBTC"), page(wbtc))
        assertEquals(UiMessage.of(R.string.journal_line_amount, namedHead("1.5", "WBTC"), to), amountLineOf(wbtc))
        assertEquals("a zero is a figure too", named("0", "USDT"), page(signed("nt:evm:ci:1", usdt, "token", "0")))
        assertEquals("a figure that is not plain digits is shown as recorded", JournalValue.Protocol("1e7"), page(signed("nt:evm:ci:1", usdt, "token", "1e7")))
        assertEquals(JournalValue.Protocol("0xbebc20"), page(signed("nt:evm:ci:1", usdt, "token", "0xbebc20")))
        assertEquals(JournalValue.Protocol("-5"), page(signed("nt:evm:ci:1", usdt, "token", "-5")))
        val unlimited = "115792089237316195423570985008687907853269984665640564039457584007913129639935"
        assertEquals(
            "an unlimited allowance is kept whole, named, and shown to its last digit",
            named("115792089237316195423570985008687907853269984665640564039457584007913129.639935", "USDT"),
            page(signed("nt:evm:ci:1", usdt, "token", unlimited)),
        )
        assertEquals(
            "a figure past the bound is cut with its mark and shown as recorded, unnamed",
            JournalValue.Protocol((unlimited + "0").take(JournalField.AMOUNT.bound - 1) + CUT_MARK),
            page(signed("nt:evm:ci:1", usdt, "token", unlimited + "0")),
        )
        assertEquals(
            "its raw figure, whole, on the line under it",
            UiMessage.of(R.string.amount_raw_units, ProtocolText.of(unlimited)),
            (rows(signed("nt:evm:ci:1", usdt, "token", unlimited)).single { it.label == R.string.journal_field_amount }.value as JournalValue.Figure).raw,
        )

        assertEquals("an unknown contract keeps the bare figure", bare, page(signed("nt:evm:ci:1", payee, "token")))
        assertEquals(
            UiMessage.of(R.string.journal_line_token, shown("12500000"), to),
            amountLineOf(signed("nt:evm:ci:1", payee, "token")),
        )
        assertEquals("another network's copy of the contract", bare, page(signed("nt:evm:ci:56", usdt, "token")))
        assertEquals("a network the pin does not hold", bare, page(signed("nt:evm:ci:424242", usdt, "token")))
        assertEquals("no contract recorded", bare, page(signed("nt:evm:ci:1", null, "token")))
        assertEquals("a swap's contract is its router, never its amount's token", bare, page(signed("nt:evm:ci:1", usdt, "token_swap")))
        assertEquals(
            UiMessage.of(R.string.journal_line_token, shown("12500000"), to),
            amountLineOf(signed("nt:evm:ci:1", usdt, "token_swap")),
        )
        assertEquals("a swap's stated scale scales it, unnamed", JournalValue.Figure("12.5", shown("12.5")), page(signed("nt:evm:ci:1", usdt, "token_swap/6")))
        assertEquals("a unit this build does not know reads raw", bare, page(signed("nt:evm:ci:1", usdt, "token_other")))
        assertEquals("a negative stated scale names nothing", bare, page(signed("nt:evm:ci:1", usdt, "token/-1")))
        assertEquals(
            "a named token's raw figure is on the line under it",
            UiMessage.of(R.string.amount_raw_units, ProtocolText.of("12500000")),
            (rows(erc20).single { it.label == R.string.journal_field_amount }.value as JournalValue.Figure).raw,
        )
        assertEquals(
            "a native amount stays the coin's whatever contract the item names",
            named("0.25", "ETH"),
            page(signed("nt:evm:ci:1", usdt, "native", "250000000000000000")),
        )
        assertEquals(
            UiMessage.of(R.string.journal_line_amount, namedHead("0.25", "ETH"), to),
            amountLineOf(signed("nt:evm:ci:1", usdt, "native", "250000000000000000")),
        )
    }

    @Test
    fun aNativeAmountOnTheRowCarriesItsCoinsTickerWhereThePageWouldName() {
        val payee = "0x71C7656EC7ab88b098defB751B7401B5f6d8976F"
        fun signed(network: String, unit: String = "native", amount: String = "250000000000000000") = record(
            JournalKind.TX_SIGN, JournalOutcome.SIGNED,
            items = listOf(
                JournalItem(
                    mapOf(JournalField.NETWORK to network, JournalField.TO to payee, JournalField.AMOUNT to amount, JournalField.UNIT to unit),
                ),
            ),
        )
        val to = ProtocolText.of(middleTruncate(payee))
        fun named(figure: String, ticker: String) = UiMessage.of(R.string.journal_line_amount, namedHead(figure, ticker), to)
        fun bare(figure: String) = UiMessage.of(R.string.journal_line_amount, shown(figure), to)
        assertEquals(named("0.25", "ETH"), amountLineOf(signed("nt:evm:ci:1")))
        assertEquals("each network its own coin", named("0.25", "BNB"), amountLineOf(signed("nt:evm:ci:97")))
        assertEquals(named("0.000015", "BTC"), amountLineOf(signed("nt:bitcoin:ci:bitcoin", amount = "1500")))
        assertEquals(named("0.000005", "SOL"), amountLineOf(signed("nt:solana:ci:mainnet", amount = "5000")))
        assertEquals("a coin named nowhere keeps the bare figure", bare("0.25"), amountLineOf(signed("nt:evm:ci:424242")))
        assertEquals("no scale here: the raw figure, never a ticker", bare("1500"), amountLineOf(signed("nt:x", amount = "1500")))
        assertEquals(
            "a send of everything keeps the bare figure",
            bare("0.25"),
            amountLineOf(signed("nt:evm:ci:1", unit = "native_all")),
        )
        assertEquals(
            "a token's amount is not the coin's",
            UiMessage.of(R.string.journal_line_token, shown("1.5"), to),
            amountLineOf(signed("nt:evm:ci:1", unit = "token/6", amount = "1500000")),
        )
        // Over every built-in chain: no ticker beside a raw figure, and no coin this build names but cannot scale.
        PINNED_CHAIN_TICKERS.forEach { (network, ticker) ->
            val line = amountLineOf(signed(network, amount = "1500"))
            assertNotEquals("$network: its ticker beside the raw figure", named("1500", ticker), line)
            assertNotEquals("$network: named here but not scaled", bare("1500"), line)
        }
    }

    @Test
    fun aSignedMessageHasItsOwnIcon() {
        assertEquals(R.drawable.ic_message, iconOf(JournalKind.MSG_SIGN))
        assertTrue(JournalKind.entries.filter { it != JournalKind.MSG_SIGN }.none { iconOf(it) == R.drawable.ic_message })
        assertEquals(R.drawable.ic_key, iconOf(JournalKind.TX_SIGN))
    }

    @Test
    fun everyKindGroupHasItsOwnWordAndItsOwnHint() {
        val groups = JournalKindFilter.entries
        assertEquals(R.string.journal_filter_all, wordOf(JournalKindFilter.ALL))
        assertEquals(R.string.journal_kind_security, wordOf(JournalKindFilter.SECURITY))
        assertEquals(groups.size, groups.map(::wordOf).toSet().size)
        assertEquals(groups.size, groups.map(::hintOf).toSet().size)
        assertEquals(R.string.journal_kind_all_hint, hintOf(JournalKindFilter.ALL))
        assertEquals(R.string.journal_kind_requests_hint, hintOf(JournalKindFilter.REQUESTS))
        assertTrue(groups.map(::hintOf).none { it in groups.map(::wordOf) })
    }

    @Test
    fun aDesktopGoesByTheNameTheLineGivesItEverywhereOnTheEntry() {
        val r = record(
            JournalKind.PAIR, JournalOutcome.PAIRED,
            mapOf(JournalField.PEER_NAME to "AirNox Wallet", JournalField.PEER_ID to "ab12"),
            numbers = mapOf(JournalField.TRANSPORT to SapSession.Transport.BLE.code.toLong()),
        )
        assertEquals(UiMessage.of(R.string.journal_paired, "office-pc"), titleOf(r, "office-pc"))
        assertEquals(
            UiMessage.of(R.string.journal_line_pair, UiMessage.Verbatim("office-pc"), UiMessage.of(R.string.journal_over_ble)),
            subtitleOf(line(r, peerName = "office-pc")),
        )
        val rows = detailOf(line(r, peerName = "office-pc")).rows
        assertTrue(JournalDetailRow(R.string.journal_field_desktop, JournalValue.Words(UiMessage.Verbatim("office-pc"))) in rows)
        assertEquals(UiMessage.of(R.string.journal_paired, "office-pc"), detailOf(line(r, peerName = "office-pc")).title)
        assertEquals("with no name given, the entry's own", UiMessage.of(R.string.journal_paired, "AirNox Wallet"), titleOf(r))
        val unnamed = record(JournalKind.TX_SIGN, JournalOutcome.DECLINED, mapOf(JournalField.PEER_ID to "ab12"))
        assertEquals(UiMessage.Verbatim("office-pc"), subtitleOf(line(unnamed, peerName = "office-pc")))
    }

    @Test
    fun aNameOtherThanTheOneRecordedShowsTheRecordedOneBesideIt() {
        val r = record(JournalKind.TX_SIGN, JournalOutcome.SIGNED, mapOf(JournalField.PEER_NAME to "Bob-laptop", JournalField.PEER_ID to "ab12"))
        fun rows(peerName: String?) = detailOf(line(r, peerName = peerName)).rows
        val renamed = rows("Office desk")
        assertTrue(JournalDetailRow(R.string.journal_field_desktop, JournalValue.Words(UiMessage.Verbatim("Office desk"))) in renamed)
        val recorded = JournalDetailRow(R.string.journal_field_recorded_as, JournalValue.Words(UiMessage.Verbatim("Bob-laptop")))
        assertEquals("right under the name shown", renamed.indexOfFirst { it.label == R.string.journal_field_desktop } + 1, renamed.indexOf(recorded))
        assertTrue("the same name: no second row", rows("Bob-laptop").none { it.label == R.string.journal_field_recorded_as })
        assertTrue("nor for spaces around it", rows(" Bob-laptop ").none { it.label == R.string.journal_field_recorded_as })
        assertTrue("no name given: the recorded one is the shown one", rows(null).none { it.label == R.string.journal_field_recorded_as })
        val blank = record(JournalKind.TX_SIGN, JournalOutcome.SIGNED, mapOf(JournalField.PEER_NAME to " ", JournalField.PEER_ID to "ab12"))
        assertTrue(
            "a blank recorded name is none",
            detailOf(line(blank, peerName = "Office desk")).rows.none { it.label == R.string.journal_field_recorded_as },
        )
    }

    @Test
    fun aBlankNameTheEntryKeptIsNoName() {
        val r = record(JournalKind.PAIR, JournalOutcome.PAIRED, mapOf(JournalField.PEER_NAME to "  ", JournalField.PEER_ID to "ab12"))
        val byFingerprint = UiMessage.of(R.string.journal_paired, ProtocolText.of("ab12"))
        assertEquals("the fingerprint stands in", byFingerprint, titleOf(r))
        assertEquals("a blank given name too", byFingerprint, titleOf(r, " "))
        val rows = detailOf(line(r)).rows
        assertTrue("no blank Desktop line", rows.none { it.label == R.string.journal_field_desktop })
        assertTrue(JournalDetailRow(R.string.journal_field_fingerprint, JournalValue.Protocol("ab12")) in rows)
    }

    @Test
    fun aJournalRefusalSaysItsCause() {
        fun refused(cause: DurableResult.Cause) =
            record(JournalKind.TX_SIGN, JournalOutcome.JOURNAL_REFUSED, numbers = mapOf(JournalField.JOURNAL_FAULT to cause.code))
        assertEquals(UiMessage.of(R.string.journal_refused_storage), endOf(refused(DurableResult.Cause.STORAGE)))
        assertEquals(UiMessage.of(R.string.journal_refused_locked), endOf(refused(DurableResult.Cause.KEY_NOT_HELD)))
        assertEquals(UiMessage.of(R.string.journal_refused_fault), endOf(refused(DurableResult.Cause.FAULT)))
        val rule = record(JournalKind.TX_SIGN, JournalOutcome.DECLINED_BY_RULE, mapOf(JournalField.RULE_TEXT to "No."))
        assertEquals(UiMessage.of(R.string.journal_end_rule, "No."), endOf(rule))
        assertNull(endOf(record(JournalKind.TX_SIGN, JournalOutcome.SIGNED)))
    }

    @Test
    fun anEntrysPageGroupsItsFieldsAndCarriesTheBroadcastReport() {
        val r = record(
            JournalKind.TX_SIGN, JournalOutcome.SIGNED,
            mapOf(
                JournalField.WALLET_NAME to "Main", JournalField.PEER_NAME to "Office", JournalField.PEER_ID to "ab12",
            ),
            numbers = mapOf(JournalField.TRANSPORT to SapSession.Transport.QR.code.toLong()),
            items = listOf(JournalItem(mapOf(JournalField.DIGEST to "dd"))),
        )
        val broadcast = JournalEntry(
            9L, record(JournalKind.TX_BROADCAST, JournalOutcome.REPORTED, mapOf(JournalField.TX_HASH to "0xhash")),
        )
        val detail = detailOf(line(r, broadcast = broadcast))
        assertEquals(UiMessage.Verbatim("Main"), detail.wallet)
        val rows = detail.rows
        assertTrue(JournalDetailRow(R.string.journal_field_digest, JournalValue.Protocol("dd")) in rows)
        assertTrue(JournalDetailRow(R.string.journal_field_tx_hash, JournalValue.Protocol("0xhash")) in rows)
        assertTrue(JournalDetailRow(R.string.journal_field_fingerprint, JournalValue.Protocol("ab12")) in rows)
        assertTrue(
            JournalDetailRow(R.string.journal_field_transport, JournalValue.Words(UiMessage.of(R.string.journal_over_qr))) in rows,
        )
        assertNull(detailOf(line(record(JournalKind.UNLOCK_LOCKOUT, JournalOutcome.LOCKED_OUT))).wallet)
    }

    @Test
    fun theTopOfThePageIsTheNumberTheMomentTheWalletAndTheTitle() {
        val r = record(JournalKind.TX_SIGN, JournalOutcome.DECLINED, mapOf(JournalField.WALLET_NAME to "Vault"))
        val detail = detailOf(JournalLine(JournalEntry(148L, r), greyed = false, epochDay = 0L, broadcast = null))
        assertEquals(148L, detail.seq)
        assertEquals(r.atMs, detail.atMs)
        assertEquals(UiMessage.Verbatim("Vault"), detail.wallet)
        assertEquals(titleOf(r), detail.title)
        val grey = detailOf(JournalLine(JournalEntry(148L, r), greyed = true, epochDay = 0L, broadcast = null))
        assertEquals("a deleted wallet keeps its mark", UiMessage.of(R.string.journal_wallet_deleted_mark, "Vault"), grey.wallet)
        assertTrue("no line repeats the wallet", detail.rows.none { it.label == R.string.journal_field_wallet })
    }

    @Test
    fun theLinesComeInThePagesOrder() {
        val r = record(
            JournalKind.TX_SIGN, JournalOutcome.DECLINED,
            mapOf(
                JournalField.PEER_NAME to "Bob-laptop", JournalField.PEER_ID to "ab12",
                JournalField.NETWORK to "nt:evm:ci:1", JournalField.NETWORK_TITLE to "Ethereum",
                JournalField.URN to "urn:path", JournalField.CONTRACT_VERSION to "v1",
            ),
            numbers = mapOf(JournalField.TRANSPORT to SapSession.Transport.BLE.code.toLong()),
            items = listOf(JournalItem(mapOf(JournalField.TO to "0xto", JournalField.AMOUNT to "1", JournalField.UNIT to "native"))),
        )
        val labels = detailOf(line(r, peerName = "Office")).rows.map { it.label }
        assertEquals(
            listOf(
                R.string.journal_field_desktop, R.string.journal_field_recorded_as, R.string.journal_field_transport,
                R.string.journal_field_outcome, R.string.journal_field_network, R.string.journal_field_path,
                R.string.journal_field_contract_version, R.string.journal_field_to, R.string.journal_field_amount,
                R.string.journal_field_fingerprint,
            ),
            labels,
        )
    }

    @Test
    fun anItemsAddressesAreBlocksOnTheirNetwork() {
        val r = record(
            JournalKind.TX_SIGN, JournalOutcome.SIGNED,
            mapOf(JournalField.NETWORK to "nt:evm:ci:1", JournalField.ADDRESS to "0xown"),
            items = listOf(
                JournalItem(mapOf(JournalField.TO to "0xto", JournalField.FROM to "0xfrom")),
                JournalItem(mapOf(JournalField.NETWORK to "nt:evm:ci:56", JournalField.TO to "0xbsc")),
            ),
        )
        val rows = detailOf(line(r)).rows
        assertTrue(JournalDetailRow(R.string.journal_field_address, JournalValue.Address("0xown", "nt:evm:ci:1")) in rows)
        assertTrue(JournalDetailRow(R.string.journal_field_to, JournalValue.Address("0xto", "nt:evm:ci:1")) in rows)
        assertTrue(JournalDetailRow(R.string.journal_field_from, JournalValue.Address("0xfrom", "nt:evm:ci:1")) in rows)
        assertTrue("an item on its own network", JournalDetailRow(R.string.journal_field_to, JournalValue.Address("0xbsc", "nt:evm:ci:56")) in rows)
        val bare = detailOf(line(record(JournalKind.TX_SIGN, JournalOutcome.SIGNED, items = listOf(JournalItem(mapOf(JournalField.TO to "x"))))))
        assertEquals("no network recorded: no picture", JournalValue.Address("x", null), bare.rows.single().value)
    }

    @Test
    fun aSignedItemShowsItsPathAndItsNetworkAndContractWhereTheyDiffer() {
        fun item(network: String, contract: String) = JournalItem(
            mapOf(JournalField.NETWORK to network, JournalField.URN to "urn:$network", JournalField.CONTRACT_VERSION to contract),
        )
        val r = record(
            JournalKind.TX_SIGN, JournalOutcome.SIGNED,
            mapOf(JournalField.NETWORK to "nt:ton:ci:mainnet", JournalField.CONTRACT_VERSION to "v4r2"),
            items = listOf(item("nt:ton:ci:mainnet", "v4r2"), item("nt:evm:ci:1", "v5r1")),
        )
        val rows = detailOf(line(r)).rows
        assertEquals(
            listOf("urn:nt:ton:ci:mainnet", "urn:nt:evm:ci:1"),
            rows.filter { it.label == R.string.journal_field_path }.map { (it.value as JournalValue.Protocol).text },
        )
        assertEquals("the same network is not repeated", 1, rows.count { it.label == R.string.journal_field_network })
        assertTrue(rows.any { it.label == R.string.journal_field_network && it.value == JournalValue.Words(UiMessage.Verbatim(NetworkNames.inSentence("nt:evm:ci:1"))) })
        assertEquals(
            "the entry's contract, then only the item's that differs",
            listOf(JournalValue.Protocol("v4r2"), JournalValue.Protocol("v5r1")),
            rows.filter { it.label == R.string.journal_field_contract_version }.map { it.value },
        )
    }

    @Test
    fun aNativeAmountWithItsTickerCarriesTheRawFigureInItsSmallestUnit() {
        fun value(network: String) = detailOf(
            line(
                record(
                    JournalKind.TX_SIGN, JournalOutcome.SIGNED,
                    items = listOf(JournalItem(mapOf(JournalField.NETWORK to network, JournalField.AMOUNT to "120000000000000000", JournalField.UNIT to "native"))),
                ),
            ),
        ).rows.single { it.label == R.string.journal_field_amount }.value as JournalValue.Figure
        assertEquals("0.12", value("nt:evm:ci:1").text)
        assertEquals(UiMessage.of(R.string.amount_raw_wei, ProtocolText.of("120000000000000000")), value("nt:evm:ci:1").raw)
        assertEquals(UiMessage.of(R.string.amount_raw_lamports, ProtocolText.of("120000000000000000")), value("nt:solana:ci:mainnet").raw)
        assertEquals(UiMessage.of(R.string.amount_raw_sat, ProtocolText.of("120000000000000000")), value("nt:bitcoin:ci:bitcoin").raw)
        assertEquals("an unnamed coin's too", UiMessage.of(R.string.amount_raw_wei, ProtocolText.of("120000000000000000")), value("nt:evm:ci:424242").raw)
    }
}

// An unnamed figure, as an amount's head places it.
private fun shown(figure: String): UiMessage = UiMessage.Verbatim(ProtocolText.of(figure))

// A named figure: "12.5 USDC", "0.25 ETH".
private fun namedHead(figure: String, name: String): UiMessage =
    UiMessage.of(R.string.amount_named, ProtocolText.of(figure), ProtocolText.of(name))

// A value without its raw line.
private fun JournalValue.bare(): JournalValue = if (this is JournalValue.Figure) copy(raw = null) else this
