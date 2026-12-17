package app.airnox.vault.ui.session

import app.airnox.vault.R
import app.airnox.vault.transport.SapSession
import app.airnox.vault.transport.SapSession.ScreenedOperation
import app.airnox.vault.transport.SapSession.ScreenedOperation.AmountUnit
import app.airnox.vault.transport.SapSession.ScreenedOperation.Code
import app.airnox.vault.transport.SapSession.ScreenedOperation.OperationKind
import app.airnox.vault.transport.SapSession.ScreenedOperation.Severity
import app.airnox.vault.ui.address.DeviceChains
import org.junit.Assert.assertEquals
import org.junit.Test

/** The confirm screen's action card: a message is LOW; a base-coin send whose amount and fee stay under its
 * network's line is MEDIUM, the request's items weighed together, and any larger one, a TON one, any token send
 * and any grant HIGH; a revocation LOW; whatever the device cannot classify UNKNOWN. */
class SigningActionTest {

    private val eth = "nt:evm:ci:1"
    private val bsc = "nt:evm:ci:56"
    private val sol = "nt:solana:ci:mainnet"
    private val tron = "nt:tron:ci:mainnet"
    private val sui = "nt:sui:ci:mainnet"
    private val btc = "nt:bitcoin:ci:bitcoin"
    private val ton = "nt:ton:ci:mainnet"

    private fun op(
        kind: OperationKind,
        amount: String = "",
        unit: AmountUnit = AmountUnit.NONE,
        nativeValue: String = "0",
        unlimited: Boolean = false,
        derived: Boolean = true,
        findings: List<Pair<Code, Severity>> = emptyList(),
        feeCap: String = "",
        gasLimit: Long = 0L,
        leadingByte: Int = -1,
    ): ScreenedOperation {
        val all = findings + if (unlimited) listOf(Code.UNLIMITED_ALLOWANCE to Severity.MUST_ACKNOWLEDGE) else emptyList()
        return ScreenedOperation(
            derivationCode = if (derived) 1 else 0, kindCode = kind.ordinal, counterparty = "c", recipient = "r", spender = "s",
            amount = amount, amountUnitCode = unit.ordinal, nativeValue = nativeValue, gasLimit = gasLimit,
            findingCodes = all.map { it.first.ordinal }.toIntArray(),
            findingSeverities = all.map { it.second.ordinal }.toIntArray(),
            findingSubjects = Array(all.size) { "s" },
            feeCap = feeCap, leadingByte = leadingByte,
        )
    }

    // A base-coin send paying [feeCap] (EVM, Solana) or [gasLimit] (Sui's budget, TRON's limit) at most.
    private fun send(raw: String, feeCap: String = "0", gasLimit: Long = 0L, findings: List<Pair<Code, Severity>> = emptyList()) =
        op(OperationKind.NATIVE_TRANSFER, raw, AmountUnit.NATIVE, raw, findings = findings, feeCap = feeCap, gasLimit = gasLimit)
    private fun allowance(
        amount: String,
        unit: AmountUnit = AmountUnit.TOKEN,
        nativeValue: String = "0",
        unlimited: Boolean = false,
        findings: List<Pair<Code, Severity>> = emptyList(),
        feeCap: String = "0",
    ) = op(OperationKind.ALLOWANCE, amount, unit, nativeValue, unlimited, findings = findings, feeCap = feeCap)

    private fun item(op: ScreenedOperation?, chainKey: String = eth) = DeviceSignRequest.Item(
        urn = "", chainKey = chainKey, chainTitle = "", digestHex = "", digestProfileId = "", screening = op,
    )

    private fun tx(
        vararg items: DeviceSignRequest.Item,
        transaction: SapSession.ScreenedTransaction? = null,
        policyBlocked: Boolean = false,
        policyFindings: List<ScreenedOperation.Finding> = emptyList(),
    ) = DeviceSignRequest(
        token = 1, kind = SapSession.PendingSignature.Kind.TRANSACTION, walletId = "w", items = items.toList(),
        transaction = transaction, messageKind = "", messageText = null, messageHex = "", undisplayable = null,
        policyBlocked = policyBlocked, policyFindings = policyFindings,
    )

    private fun message(kind: String) = DeviceSignRequest(
        token = 1, kind = SapSession.PendingSignature.Kind.MESSAGE, walletId = "w", items = listOf(item(null)),
        transaction = null, messageKind = kind, messageText = "hi", messageHex = "6869", undisplayable = null,
    )

    private fun utxo(
        leaving: String,
        derived: Boolean = true,
        fee: String = "0",
        findings: List<Pair<Code, Severity>> = emptyList(),
    ) = SapSession.ScreenedTransaction(
        if (derived) 1 else 0, leaving, "", fee, arrayOf("bc1q"), arrayOf(leaving), booleanArrayOf(false),
        findings.map { it.first.ordinal }.toIntArray(), findings.map { it.second.ordinal }.toIntArray(),
        Array(findings.size) { "s" },
    )

    private fun card(risk: SigningRisk, action: SigningAction, standard: Int? = null, envelope: Int? = null) =
        ActionCard(risk, action, standard, envelope)

    // The first byte of an EVM preimage: a typed envelope's type, or a legacy RLP list's header.
    private val type2 = 0x02
    private val type1 = 0x01
    private val legacyList = 0xf8

    @Test
    fun `the networks under test are the ones their tickers say`() {
        assertEquals("ETH", DeviceChains.tickerOf(eth))
        assertEquals("BNB", DeviceChains.tickerOf(bsc))
        assertEquals("SOL", DeviceChains.tickerOf(sol))
        assertEquals("BTC", DeviceChains.tickerOf(btc))
        assertEquals("TON", DeviceChains.tickerOf(ton))
    }

    @Test
    fun `a message signature is low, and names EIP-191 only for an eip191 message`() {
        assertEquals(card(SigningRisk.LOW, SigningAction.MESSAGE_SIGNING, R.string.signing_standard_eip191), actionCardOf(message("eip191")))
        for (kind in listOf("tron_msg_v2", "sui_msg", "solana_msg", "")) {
            assertEquals(kind, card(SigningRisk.LOW, SigningAction.MESSAGE_SIGNING), actionCardOf(message(kind)))
        }
    }

    @Test
    fun `an ether send under a hundredth is medium, and at a hundredth high`() {
        assertEquals(card(SigningRisk.MEDIUM, SigningAction.TRANSFER), actionCardOf(tx(item(send("9999999999999999")))))
        assertEquals(card(SigningRisk.MEDIUM, SigningAction.TRANSFER), actionCardOf(tx(item(send("0")))))
        assertEquals(card(SigningRisk.HIGH, SigningAction.TRANSFER), actionCardOf(tx(item(send("10000000000000000")))))
        assertEquals(card(SigningRisk.HIGH, SigningAction.TRANSFER), actionCardOf(tx(item(send("100000000000000000")))))
    }

    @Test
    fun `any other base coin's line is a tenth, an EVM one's included`() {
        assertEquals(SigningRisk.MEDIUM, actionCardOf(tx(item(send("99999999"), sol))).risk)
        assertEquals(SigningRisk.HIGH, actionCardOf(tx(item(send("100000000"), sol))).risk)
        assertEquals(SigningRisk.MEDIUM, actionCardOf(tx(item(send("99999999999999999"), bsc))).risk)
        assertEquals(SigningRisk.HIGH, actionCardOf(tx(item(send("100000000000000000"), bsc))).risk)
    }

    @Test
    fun `a send the device cannot weigh is unknown, and a send of everything high`() {
        assertEquals(SigningRisk.UNKNOWN, itemCard(op(OperationKind.NATIVE_TRANSFER, "1x", AmountUnit.NATIVE), eth).risk)
        assertEquals(SigningRisk.UNKNOWN, itemCard(op(OperationKind.NATIVE_TRANSFER, "", AmountUnit.NATIVE), eth).risk)
        assertEquals(SigningRisk.UNKNOWN, itemCard(op(OperationKind.NATIVE_TRANSFER, "5", AmountUnit.NONE), eth).risk)
        assertEquals(SigningRisk.UNKNOWN, itemCard(send("5"), "nt:unknown:ci:1").risk)
        assertEquals(
            card(SigningRisk.HIGH, SigningAction.TRANSFER),
            itemCard(op(OperationKind.NATIVE_TRANSFER, "", AmountUnit.NATIVE_ALL, ""), sui),
        )
    }

    @Test
    fun `a token send is high at any amount, with the standard its family's call follows`() {
        val token = op(OperationKind.TOKEN_TRANSFER, "1", AmountUnit.TOKEN)
        assertEquals(card(SigningRisk.HIGH, SigningAction.TOKEN_TRANSFER, R.string.signing_standard_erc20), itemCard(token, eth))
        assertEquals(card(SigningRisk.HIGH, SigningAction.TOKEN_TRANSFER, R.string.signing_standard_trc20), itemCard(token, tron))
        assertEquals(card(SigningRisk.HIGH, SigningAction.TOKEN_TRANSFER), itemCard(token, sol))
        assertEquals(card(SigningRisk.HIGH, SigningAction.ASSET_TRANSFER), itemCard(token, sui))
    }

    @Test
    fun `an EVM transaction names its envelope after the call's standard, read off its preimage's first byte`() {
        val erc20 = R.string.signing_standard_erc20
        for ((lead, envelope) in listOf(type2 to R.string.signing_standard_eip1559, type1 to R.string.signing_standard_eip2930)) {
            val token = op(OperationKind.TOKEN_TRANSFER, "1", AmountUnit.TOKEN, leadingByte = lead)
            assertEquals(card(SigningRisk.HIGH, SigningAction.TOKEN_TRANSFER, erc20, envelope), itemCard(token, eth))
            assertEquals(card(SigningRisk.HIGH, SigningAction.TOKEN_TRANSFER, erc20, envelope), actionCardOf(tx(item(token))))
            val coin = op(OperationKind.NATIVE_TRANSFER, "1", AmountUnit.NATIVE, "1", feeCap = "0", leadingByte = lead)
            assertEquals(card(SigningRisk.MEDIUM, SigningAction.TRANSFER, null, envelope), actionCardOf(tx(item(coin, bsc))))
            val zero = op(OperationKind.ALLOWANCE, "0", AmountUnit.TOKEN, feeCap = "0", leadingByte = lead)
            assertEquals(card(SigningRisk.UNKNOWN, SigningAction.APPROVAL, null, envelope), itemCard(zero, eth))
        }
    }

    @Test
    fun `a legacy transaction names only the call's standard, and a plain coin send in one nothing`() {
        val token = op(OperationKind.TOKEN_TRANSFER, "1", AmountUnit.TOKEN, leadingByte = legacyList)
        assertEquals(card(SigningRisk.HIGH, SigningAction.TOKEN_TRANSFER, R.string.signing_standard_erc20), itemCard(token, eth))
        val coin = op(OperationKind.NATIVE_TRANSFER, "1", AmountUnit.NATIVE, "1", feeCap = "0", leadingByte = 0xc0)
        assertEquals(card(SigningRisk.MEDIUM, SigningAction.TRANSFER), actionCardOf(tx(item(coin))))
    }

    @Test
    fun `no envelope is named off a preimage the device did not derive, on another family, or for a byte it does not know`() {
        val unread = op(OperationKind.TOKEN_TRANSFER, "1", AmountUnit.TOKEN, derived = false, leadingByte = type2)
        assertEquals(null, envelopeOf(unread, eth))
        assertEquals(card(SigningRisk.UNKNOWN, SigningAction.UNKNOWN), actionCardOf(tx(item(unread))))
        val token = op(OperationKind.TOKEN_TRANSFER, "1", AmountUnit.TOKEN, leadingByte = type2)
        assertEquals(card(SigningRisk.HIGH, SigningAction.TOKEN_TRANSFER, R.string.signing_standard_trc20), itemCard(token, tron))
        assertEquals(card(SigningRisk.HIGH, SigningAction.TOKEN_TRANSFER), itemCard(token, sol))
        for (lead in listOf(-1, 0x00, 0x03, 0x7f)) {
            assertEquals("byte $lead", null, envelopeOf(op(OperationKind.TOKEN_TRANSFER, leadingByte = lead), eth))
        }
    }

    @Test
    fun `several EVM items name their envelope only when they share it`() {
        fun send(lead: Int) = item(op(OperationKind.NATIVE_TRANSFER, "1", AmountUnit.NATIVE, "1", feeCap = "0", leadingByte = lead))
        assertEquals(card(SigningRisk.MEDIUM, SigningAction.TRANSFER, null, R.string.signing_standard_eip1559), actionCardOf(tx(send(type2), send(type2))))
        assertEquals(card(SigningRisk.MEDIUM, SigningAction.TRANSFER), actionCardOf(tx(send(type2), send(legacyList))))
        assertEquals(card(SigningRisk.MEDIUM, SigningAction.TRANSFER), actionCardOf(tx(send(type2), send(type1))))
    }

    @Test
    fun `an allowance of zero that moves nothing is a low revocation on Solana, and unknown on EVM and TRON`() {
        assertEquals(card(SigningRisk.LOW, SigningAction.REVOCATION), itemCard(allowance("0"), sol))
        assertEquals(card(SigningRisk.LOW, SigningAction.REVOCATION), itemCard(allowance("000"), sol))
        // There a zero may be increaseAllowance(spender, 0), which ends nothing.
        assertEquals(card(SigningRisk.UNKNOWN, SigningAction.APPROVAL), itemCard(allowance("0"), eth))
        assertEquals(card(SigningRisk.UNKNOWN, SigningAction.APPROVAL), itemCard(allowance("000"), tron))
    }

    @Test
    fun `an allowance that grants is high`() {
        assertEquals(card(SigningRisk.HIGH, SigningAction.APPROVAL), itemCard(allowance("1"), eth))
        assertEquals(card(SigningRisk.HIGH, SigningAction.APPROVAL), itemCard(allowance("100"), eth))
        assertEquals(card(SigningRisk.HIGH, SigningAction.APPROVAL), itemCard(allowance("", AmountUnit.NONE, unlimited = true), eth))
        // Zero beside an unbounded finding is not a revocation: the finding wins.
        assertEquals(card(SigningRisk.HIGH, SigningAction.APPROVAL), itemCard(allowance("0", unlimited = true), eth))
    }

    @Test
    fun `an allowance the bytes do not size, or one that also moves coin, is unknown`() {
        assertEquals(card(SigningRisk.UNKNOWN, SigningAction.APPROVAL), itemCard(allowance("", AmountUnit.NONE), eth))
        assertEquals(card(SigningRisk.UNKNOWN, SigningAction.APPROVAL), itemCard(allowance("0", nativeValue = "5"), eth))
        assertEquals(card(SigningRisk.UNKNOWN, SigningAction.APPROVAL), itemCard(allowance("0", nativeValue = ""), sol))
        assertEquals(card(SigningRisk.UNKNOWN, SigningAction.APPROVAL), itemCard(allowance("0x", AmountUnit.TOKEN), eth))
    }

    @Test
    fun `only an allowance of zero that moves no coin is a zero allowance, a revocation only on Solana`() {
        assertEquals(ZeroAllowance.REVOKES, allowance("0").zeroAllowance(sol))
        assertEquals(ZeroAllowance.REVOKES, allowance("000").zeroAllowance(sol))
        assertEquals(ZeroAllowance.UNSURE, allowance("0").zeroAllowance(eth))
        assertEquals(ZeroAllowance.UNSURE, allowance("0").zeroAllowance(tron))
        // A family whose screening has no allowance today: its zero is not known to take a right away.
        assertEquals(ZeroAllowance.UNSURE, allowance("0").zeroAllowance(sui))
        for (chain in listOf(sol, eth, tron, sui)) {
            assertEquals(chain, ZeroAllowance.NONE, allowance("1").zeroAllowance(chain))
            assertEquals(chain, ZeroAllowance.NONE, allowance("0", unlimited = true).zeroAllowance(chain))
            assertEquals(chain, ZeroAllowance.NONE, allowance("", AmountUnit.NONE, unlimited = true).zeroAllowance(chain))
            assertEquals(chain, ZeroAllowance.NONE, allowance("0x", AmountUnit.TOKEN).zeroAllowance(chain))
            assertEquals(chain, ZeroAllowance.NONE, allowance("0", nativeValue = "5").zeroAllowance(chain))
        }
    }

    @Test
    fun `a swap is high, and what the table does not rate is unknown`() {
        assertEquals(card(SigningRisk.HIGH, SigningAction.SWAP), itemCard(op(OperationKind.SWAP, "1", AmountUnit.TOKEN), eth))
        assertEquals(card(SigningRisk.UNKNOWN, SigningAction.DEPLOYMENT), itemCard(op(OperationKind.CONTRACT_CREATION), eth))
        assertEquals(card(SigningRisk.UNKNOWN, SigningAction.TEXT), itemCard(op(OperationKind.MESSAGE), eth))
        assertEquals(card(SigningRisk.UNKNOWN, SigningAction.UNKNOWN), itemCard(op(OperationKind.UNKNOWN), eth))
    }

    @Test
    fun `a swap that states no amount and carries a grant does not revoke, and stays a high swap`() {
        // A router call with a limited Permit2 grant: the swap's amount is 0, its allowance finding names the grant.
        val swap = op(OperationKind.SWAP, "0", AmountUnit.TOKEN, findings = listOf(Code.ALLOWANCE to Severity.NOTE), feeCap = "0")
        for (chain in listOf(sol, eth)) {
            assertEquals(chain, ZeroAllowance.NONE, swap.zeroAllowance(chain))
            assertEquals(chain, ZeroAllowance.NONE, swap.zeroAllowanceOf(swap.findings.single(), chain))
        }
        assertEquals(card(SigningRisk.HIGH, SigningAction.SWAP), itemCard(swap, eth))
        assertEquals(card(SigningRisk.HIGH, SigningAction.SWAP), actionCardOf(tx(item(swap))))
    }

    @Test
    fun `an item the device did not read is unknown, whatever it claims`() {
        assertEquals(card(SigningRisk.UNKNOWN, SigningAction.UNKNOWN), itemCard(null, eth))
        val unread = op(OperationKind.NATIVE_TRANSFER, "1", AmountUnit.NATIVE, derived = false)
        assertEquals(card(SigningRisk.UNKNOWN, SigningAction.UNKNOWN), itemCard(unread, eth))
        assertEquals(card(SigningRisk.UNKNOWN, SigningAction.UNKNOWN), actionCardOf(tx()))
    }

    @Test
    fun `several items show the highest risk, ranking unknown under high and over medium`() {
        val small = item(send("1"), sol)
        val revoke = item(allowance("0"), sol)
        val token = item(op(OperationKind.TOKEN_TRANSFER, "1", AmountUnit.TOKEN))
        val unknown = item(op(OperationKind.UNKNOWN))
        assertEquals(card(SigningRisk.MEDIUM, SigningAction.SEVERAL), actionCardOf(tx(revoke, small)))
        assertEquals(card(SigningRisk.UNKNOWN, SigningAction.SEVERAL), actionCardOf(tx(small, unknown)))
        assertEquals(card(SigningRisk.HIGH, SigningAction.SEVERAL), actionCardOf(tx(unknown, token)))
        assertEquals(card(SigningRisk.LOW, SigningAction.REVOCATION), actionCardOf(tx(revoke, revoke)))
        assertEquals(
            card(SigningRisk.HIGH, SigningAction.TOKEN_TRANSFER, R.string.signing_standard_erc20),
            actionCardOf(tx(token, token)),
        )
    }

    @Test
    fun `a described UTXO transaction is a transfer of what leaves it, under a thousandth of a bitcoin medium`() {
        val unread = item(null, btc)
        assertEquals(card(SigningRisk.MEDIUM, SigningAction.TRANSFER), actionCardOf(tx(unread, unread, transaction = utxo("99999"))))
        assertEquals(card(SigningRisk.HIGH, SigningAction.TRANSFER), actionCardOf(tx(unread, transaction = utxo("100000"))))
        // Undescribed, or derived with no total leaving, it is rated by its items, which the device could not read.
        assertEquals(card(SigningRisk.UNKNOWN, SigningAction.UNKNOWN), actionCardOf(tx(unread, transaction = utxo(""))))
        assertEquals(card(SigningRisk.UNKNOWN, SigningAction.UNKNOWN), actionCardOf(tx(unread, transaction = utxo("1", derived = false))))
    }

    @Test
    fun `the fee counts toward the line, on every family that states one`() {
        // Ether: 0.005 sent, 0.005 at most in fees, is the line itself.
        assertEquals(SigningRisk.MEDIUM, itemCard(send("5000000000000000", feeCap = "4999999999999999"), eth).risk)
        assertEquals(SigningRisk.HIGH, itemCard(send("5000000000000000", feeCap = "5000000000000000"), eth).risk)
        assertEquals(SigningRisk.HIGH, itemCard(send("1", feeCap = "1000000000000000000"), eth).risk)
        // Solana's fee cap, in lamports.
        assertEquals(SigningRisk.MEDIUM, itemCard(send("50000000", feeCap = "49999999"), sol).risk)
        assertEquals(SigningRisk.HIGH, itemCard(send("50000000", feeCap = "50000000"), sol).risk)
        // Sui's gas budget is the fee, not a count of gas.
        assertEquals(SigningRisk.MEDIUM, itemCard(send("50000000", gasLimit = 49_999_999L), sui).risk)
        assertEquals(SigningRisk.HIGH, itemCard(send("50000000", gasLimit = 50_000_000L), sui).risk)
        // EVM's and Solana's fee is the cap, never the gas count beside it.
        assertEquals(SigningRisk.MEDIUM, itemCard(send("1", feeCap = "0", gasLimit = 9_000_000_000_000_000_000L), eth).risk)
        assertEquals(SigningRisk.MEDIUM, itemCard(send("1", feeCap = "0", gasLimit = 1_000_000_000L), sol).risk)
        // Bitcoin: what leaves plus the fee the spent coins vouch for.
        val unread = item(null, btc)
        assertEquals(SigningRisk.MEDIUM, actionCardOf(tx(unread, transaction = utxo("50000", fee = "49999"))).risk)
        assertEquals(SigningRisk.HIGH, actionCardOf(tx(unread, transaction = utxo("50000", fee = "50000"))).risk)
    }

    @Test
    fun `a send whose fee the device did not read is unknown`() {
        assertEquals(SigningRisk.UNKNOWN, itemCard(send("1", feeCap = ""), eth).risk)
        assertEquals(SigningRisk.UNKNOWN, itemCard(send("1", feeCap = "1x"), sol).risk)
        assertEquals(SigningRisk.UNKNOWN, actionCardOf(tx(item(null, btc), transaction = utxo("1", fee = ""))).risk)
    }

    @Test
    fun `a Sui budget of zero is a fee the device did not read`() {
        assertEquals(SigningRisk.UNKNOWN, itemCard(send("1", gasLimit = 0L), sui).risk)
        assertEquals(SigningRisk.MEDIUM, itemCard(send("1", gasLimit = 1L), sui).risk)
    }

    @Test
    fun `a TRON coin send is never medium, since what it pays in fees is not in its bytes`() {
        // A TransferContract carries no fee limit, and a limit never covers the bandwidth burn or a new account's fee.
        assertEquals(card(SigningRisk.UNKNOWN, SigningAction.TRANSFER), itemCard(send("1"), tron))
        assertEquals(SigningRisk.UNKNOWN, itemCard(send("50000", gasLimit = 49_999L), tron).risk)
        assertEquals(SigningRisk.UNKNOWN, actionCardOf(tx(item(send("1"), tron), item(send("1"), tron))).risk)
    }

    @Test
    fun `a send at or over the line is high, even when its fee is not read`() {
        // 1000 TRX, and the line itself (0.1 TRX), with no fee read; just under the line the fee decides, so unknown.
        assertEquals(card(SigningRisk.HIGH, SigningAction.TRANSFER), itemCard(send("1000000000"), tron))
        assertEquals(SigningRisk.HIGH, itemCard(send("100000"), tron).risk)
        assertEquals(SigningRisk.UNKNOWN, itemCard(send("99999"), tron).risk)
        // A Sui budget of 0: 1 SUI, the line, and just under it.
        assertEquals(SigningRisk.HIGH, itemCard(send("1000000000", gasLimit = 0L), sui).risk)
        assertEquals(SigningRisk.HIGH, itemCard(send("100000000", gasLimit = 0L), sui).risk)
        assertEquals(SigningRisk.UNKNOWN, itemCard(send("99999999", gasLimit = 0L), sui).risk)
        // An EVM fee cap the device did not read, and a described bitcoin transaction with no fee.
        assertEquals(SigningRisk.HIGH, itemCard(send("10000000000000000", feeCap = ""), eth).risk)
        assertEquals(SigningRisk.UNKNOWN, itemCard(send("9999999999999999", feeCap = ""), eth).risk)
        val unread = item(null, btc)
        assertEquals(SigningRisk.HIGH, actionCardOf(tx(unread, transaction = utxo("100000", fee = ""))).risk)
        assertEquals(SigningRisk.UNKNOWN, actionCardOf(tx(unread, transaction = utxo("99999", fee = ""))).risk)
        // Two Solana sends of 0.06 with a revocation whose fee is not read: 0.12 leaves on the amounts alone.
        val revoke = item(allowance("0", feeCap = ""), sol)
        assertEquals(SigningRisk.HIGH, actionCardOf(tx(item(send("60000000"), sol), item(send("60000000"), sol), revoke)).risk)
        assertEquals(SigningRisk.HIGH, actionCardOf(tx(item(send("50000000"), sol), item(send("50000000"), sol), revoke)).risk)
        assertEquals(SigningRisk.UNKNOWN, actionCardOf(tx(item(send("50000000"), sol), item(send("49999999"), sol), revoke)).risk)
    }

    @Test
    fun `a request is weighed whole, every item's coin and fee toward one line`() {
        // Two ether sends of 0.006, each paying at most 0.0004: each under the line, 0.0128 together over it.
        val each = item(send("6000000000000000", feeCap = "400000000000000"))
        assertEquals(SigningRisk.MEDIUM, actionCardOf(tx(each)).risk)
        assertEquals(SigningRisk.HIGH, actionCardOf(tx(each, each)).risk)
        val small = item(send("1000000000000000", feeCap = "1000000000000000"))
        assertEquals(SigningRisk.MEDIUM, actionCardOf(tx(small, small, small, small)).risk)
        // A Solana revocation moves no coin, but its fee leaves the wallet too: 0.05 + 0.04 + 0.01 is the line itself.
        val send = item(send("50000000", feeCap = "40000000"), sol)
        assertEquals(SigningRisk.MEDIUM, actionCardOf(tx(send, item(allowance("0", feeCap = "9999999"), sol))).risk)
        assertEquals(SigningRisk.HIGH, actionCardOf(tx(send, item(allowance("0", feeCap = "10000000"), sol))).risk)
        // One item whose fee the device did not read leaves the whole unread.
        val smallSol = item(send("1000000", feeCap = "1000000"), sol)
        assertEquals(SigningRisk.UNKNOWN, actionCardOf(tx(smallSol, item(allowance("0", feeCap = ""), sol))).risk)
    }

    @Test
    fun `sends on two networks are not summed into one line, so the request is unknown`() {
        val ether = item(send("1000000000000000"))
        val bnb = item(send("1000000000000000"), bsc)
        assertEquals(SigningRisk.MEDIUM, actionCardOf(tx(ether, ether)).risk)
        assertEquals(SigningRisk.UNKNOWN, actionCardOf(tx(ether, bnb)).risk)
    }

    @Test
    fun `a TON coin send is high at any amount, since its send mode may carry the whole balance`() {
        assertEquals(card(SigningRisk.HIGH, SigningAction.TRANSFER), itemCard(send("1"), ton))
        assertEquals(card(SigningRisk.HIGH, SigningAction.TRANSFER), actionCardOf(tx(item(send("50000000"), ton))))
    }

    @Test
    fun `the findings a plain send or a revocation carries leave its risk where it is`() {
        val listed = listOf(
            Code.KNOWN_GOOD_CONTRACT to Severity.NOTE,
            Code.UNVERIFIED_CONTRACT to Severity.WARNING,
            Code.ALLOWANCE to Severity.WARNING,
            Code.UNNAMED_TOKEN to Severity.NOTE,
        )
        for (f in listed) {
            assertEquals("$f", SigningRisk.LOW, actionCardOf(tx(item(allowance("0", findings = listOf(f)), sol))).risk)
            assertEquals("$f", SigningRisk.MEDIUM, actionCardOf(tx(item(send("1", findings = listOf(f))))).risk)
        }
    }

    @Test
    fun `any other finding lifts a low or medium request to unknown, and a draining one to high`() {
        val high = setOf(Code.SIGNATURE_NEVER_EXPIRES, Code.CONTROL_HANDED_OVER, Code.ACCOUNT_CLOSED_TO_OTHER)
        val listed = setOf(Code.KNOWN_GOOD_CONTRACT, Code.UNVERIFIED_CONTRACT, Code.ALLOWANCE)
        for (code in Code.entries - listed) {
            val f = listOf(code to Severity.WARNING)
            val want = if (code in high) SigningRisk.HIGH else SigningRisk.UNKNOWN
            // An unbounded allowance is a grant before any lift.
            val revoking = if (code == Code.UNLIMITED_ALLOWANCE) SigningRisk.HIGH else want
            assertEquals("$code", revoking, actionCardOf(tx(item(allowance("0", findings = f), sol))).risk)
            assertEquals("$code", want, actionCardOf(tx(item(send("1", findings = f)))).risk)
        }
        // An unnamed token is on the list only as a note.
        for (severity in Severity.entries - Severity.NOTE) {
            val f = listOf(Code.UNNAMED_TOKEN to severity)
            assertEquals("$severity", SigningRisk.UNKNOWN, actionCardOf(tx(item(send("1", findings = f)))).risk)
        }
        // A lift never lowers: a HIGH item stays HIGH beside an unknown finding.
        val token = op(OperationKind.TOKEN_TRANSFER, "1", AmountUnit.TOKEN, findings = listOf(Code.UNRECOGNISED_CALL to Severity.WARNING))
        assertEquals(SigningRisk.HIGH, actionCardOf(tx(item(token))).risk)
    }

    @Test
    fun `a finding on the transaction or from the filter lifts the request too`() {
        val unread = item(null, btc)
        val bound = Code.TRANSACTION_NOT_BOUND to Severity.MUST_ACKNOWLEDGE
        assertEquals(SigningRisk.UNKNOWN, actionCardOf(tx(unread, transaction = utxo("1", findings = listOf(bound)))).risk)
        val system = ScreenedOperation.Finding(Code.SYSTEM_ADDRESS, Severity.WARNING, "s")
        assertEquals(SigningRisk.UNKNOWN, actionCardOf(tx(item(send("1")), policyFindings = listOf(system))).risk)
        // Two items: the one with a draining finding lifts the whole request.
        val handedOver = send("1", findings = listOf(Code.CONTROL_HANDED_OVER to Severity.MUST_ACKNOWLEDGE))
        assertEquals(SigningRisk.HIGH, actionCardOf(tx(item(send("1")), item(handedOver))).risk)
    }

    @Test
    fun `a request the filter refused is high, whatever it does`() {
        assertEquals(card(SigningRisk.HIGH, SigningAction.REVOCATION), actionCardOf(tx(item(allowance("0"), sol), policyBlocked = true)))
        assertEquals(card(SigningRisk.HIGH, SigningAction.TRANSFER), actionCardOf(tx(item(send("1")), policyBlocked = true)))
        val refusedMessage = message("eip191").copy(policyBlocked = true)
        assertEquals(SigningRisk.HIGH, actionCardOf(refusedMessage).risk)
    }

    private fun permit(op: ScreenedOperation) = message("eip712").copy(items = listOf(item(op)))

    @Test
    fun `a token permission is the approval it grants, under EIP-712`() {
        val high = card(SigningRisk.HIGH, SigningAction.APPROVAL, R.string.signing_standard_eip712)
        val grant = listOf(Code.UNVERIFIED_CONTRACT to Severity.NOTE, Code.ALLOWANCE to Severity.WARNING)
        assertEquals(high, actionCardOf(permit(allowance("5", findings = grant, feeCap = ""))))
        assertEquals(high, actionCardOf(permit(allowance("5", unlimited = true, feeCap = ""))))
        assertEquals(
            card(SigningRisk.UNKNOWN, SigningAction.APPROVAL, R.string.signing_standard_eip712),
            actionCardOf(permit(allowance("0", feeCap = ""))),
        )
    }

    @Test
    fun `a token permission with nothing read is unknown, never a low message`() {
        val unknown = card(SigningRisk.UNKNOWN, SigningAction.UNKNOWN, R.string.signing_standard_eip712)
        assertEquals(unknown, actionCardOf(message("eip712")))
        assertEquals(unknown, actionCardOf(message("eip712").copy(items = emptyList())))
    }
}
