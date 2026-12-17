package app.airnox.vault.ui.session

import app.airnox.vault.R
import app.airnox.vault.chain.NetworkNames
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

/** What a decision notice names ([decisionAbout]): the journal's own line for the request, so the notice under the
 * confirm screen and the journal's row say the same payee and amount, and the network in a sentence. */
class DecisionAboutTest {

    private val evmUrn = "urn:mhda:nt:evm:ci:1:dt:bip44:dp:m/44'/60'/0'/0/0:wi:73c5da0a03d2d080"
    private val payee = "0x8b2E5f0aD71c4B93e06A2f58C1d7E4b9C3d941aF"

    private fun screened(kind: Int, counterparty: String = "", recipient: String = "", amount: String = "", unit: Int = 0) =
        SapSession.ScreenedOperation(
            derivationCode = 1, kindCode = kind, counterparty = counterparty, recipient = recipient, spender = "",
            amount = amount, amountUnitCode = unit, nativeValue = "0", gasLimit = 21000L,
            findingCodes = IntArray(0), findingSeverities = IntArray(0), findingSubjects = emptyArray(),
        )

    private fun unread() = SapSession.ScreenedOperation(
        derivationCode = 0, kindCode = 0, counterparty = "", recipient = "", spender = "", amount = "",
        amountUnitCode = 0, nativeValue = "", gasLimit = 0L,
        findingCodes = IntArray(0), findingSeverities = IntArray(0), findingSubjects = emptyArray(),
    )

    private fun request(
        kindCode: Int = 1,
        screening: Array<SapSession.ScreenedOperation> = arrayOf(unread()),
        chainKey: String = "nt:evm:ci:1",
    ) =
        DeviceSignRequest.of(
            SapSession.PendingSignature(
                1L, kindCode, "73c5da0a03d2d080", arrayOf(evmUrn.replace("nt:evm:ci:1", chainKey)), arrayOf(chainKey),
                arrayOf(ByteArray(32)),
                arrayOf("evm-keccak256"), if (kindCode == 2) "eip191" else "", if (kindCode == 2) "hi".toByteArray() else ByteArray(0),
                if (kindCode == 2) emptyArray() else screening, SapSession.ScreenedTransaction.EMPTY,
            ),
        )

    @Test
    fun `a native send is named by its amount, its payee and its network`() {
        val about = requireNotNull(decisionAbout(request(screening = arrayOf(screened(1, counterparty = payee, amount = "120000000000000000", unit = 1)))))
        val line = about.line as UiMessage.Words
        assertEquals(R.string.journal_line_amount, line.id)
        assertEquals(UiMessage.of(R.string.amount_named, ProtocolText.of("0.12"), ProtocolText.of("ETH")), line.args[0])
        assertEquals(ProtocolText.of(middleTruncate(payee)), line.args[1])
        assertEquals(NetworkNames.inSentence("nt:evm:ci:1"), about.network)
        assertFalse(about.message)
    }

    @Test
    fun `a token send names the beneficiary, not the contract`() {
        val about = requireNotNull(
            decisionAbout(request(screening = arrayOf(screened(3, counterparty = "0x" + "5a".repeat(20), recipient = payee, amount = "1000000", unit = 2)))),
        )
        val line = about.line as UiMessage.Words
        assertTrue(line.args.contains(ProtocolText.of(middleTruncate(payee))))
    }

    @Test
    fun `a request with no single payee is named by its kind and network alone`() {
        val tx = requireNotNull(decisionAbout(request()))
        assertNull(tx.line)
        assertFalse(tx.message)
        val msg = requireNotNull(decisionAbout(request(kindCode = 2)))
        assertNull(msg.line)
        assertTrue(msg.message)
        assertEquals(NetworkNames.inSentence("nt:evm:ci:1"), msg.network)
    }

    @Test
    fun `the network named is the request's own`() {
        // Sepolia, not the mainnet a notice could fall back to: "on Ethereum" under a testnet send would misname it.
        val sepolia = "nt:evm:ci:11155111"
        val about = requireNotNull(decisionAbout(request(chainKey = sepolia)))
        assertEquals(NetworkNames.inSentence(sepolia), about.network)
        assertNotEquals(NetworkNames.inSentence("nt:evm:ci:1"), about.network)
    }

    @Test
    fun `a request with no item names nothing`() {
        val ragged = DeviceSignRequest.of(
            SapSession.PendingSignature(
                1L, 1, "73c5da0a03d2d080", arrayOf(evmUrn), arrayOf("nt:evm:ci:1", "nt:evm:ci:1"), arrayOf(ByteArray(32)),
                arrayOf("evm-keccak256"), "", ByteArray(0), arrayOf(unread()), SapSession.ScreenedTransaction.EMPTY,
            ),
        )
        assertNull(decisionAbout(ragged))
    }

    @Test
    fun `a request that pays several payees names none of them`() {
        // Two EVM items, each with its own payee: one of them in the title would read as the only one.
        val other = "0x" + "7c".repeat(20)
        val two = DeviceSignRequest.of(
            SapSession.PendingSignature(
                1L, 1, "73c5da0a03d2d080", arrayOf(evmUrn, evmUrn), arrayOf("nt:evm:ci:1", "nt:evm:ci:1"),
                arrayOf(ByteArray(32), ByteArray(32)), arrayOf("evm-keccak256", "evm-keccak256"), "", ByteArray(0),
                arrayOf(
                    screened(1, counterparty = payee, amount = "120000000000000000", unit = 1),
                    screened(1, counterparty = other, amount = "5000000000000000", unit = 1),
                ),
                SapSession.ScreenedTransaction.EMPTY,
            ),
        )
        val about = requireNotNull(decisionAbout(two))
        assertNull(about.line)
        assertFalse(about.message)
    }

    @Test
    fun `a bitcoin send to two payees names none of them, and one payee beside its change is named`() {
        val btcUrn = "urn:mhda:nt:bitcoin:ci:bitcoin:dt:bip84:dp:m/84'/0'/0'/0/0:wi:73c5da0a03d2d080"
        fun btc(addresses: Array<String>, values: Array<String>, change: BooleanArray) = DeviceSignRequest.of(
            SapSession.PendingSignature(
                1L, 1, "73c5da0a03d2d080", arrayOf(btcUrn), arrayOf("nt:bitcoin:ci:bitcoin"), arrayOf(ByteArray(32)),
                arrayOf("btc-legacy-bip143"), "", ByteArray(0), arrayOf(unread()),
                SapSession.ScreenedTransaction(
                    1, "", "", "", addresses, values, change, IntArray(0), IntArray(0), emptyArray(),
                ),
            ),
        )
        val a = "bc1qar0srrr7xfkvy5l643lydnw9re59gtzzwf5mdq"
        val b = "bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4"
        val two = requireNotNull(decisionAbout(btc(arrayOf(a, b), arrayOf("50000000", "1000000"), booleanArrayOf(false, false))))
        assertNull(two.line)
        val one = requireNotNull(decisionAbout(btc(arrayOf(a, b), arrayOf("50000000", "1000000"), booleanArrayOf(false, true))))
        assertTrue((one.line as UiMessage.Words).args.contains(ProtocolText.of(middleTruncate(a))))
    }
}
