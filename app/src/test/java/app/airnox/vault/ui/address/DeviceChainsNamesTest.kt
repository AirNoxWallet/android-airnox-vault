package app.airnox.vault.ui.address

import app.airnox.vault.chain.PINNED_TEST_NETWORKS
import app.airnox.vault.text.ProtocolText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The names a request's screen gives a chain: the network dictionary's for any network it names, and a
 * test-network mark only where `data/chains.json` puts one. */
class DeviceChainsNamesTest {

    @Test
    fun `a roster chain is named and not marked`() {
        val name = DeviceChains.nameOf("nt:bitcoin:ci:bitcoin")
        assertEquals("Bitcoin", name.title)
        assertFalse(name.testnet)
    }

    @Test
    fun `the roster wears the dictionary's names, TRON in its own spelling`() {
        assertEquals(
            listOf("Bitcoin", "Ethereum", "TRON", "Solana", "Sui", "TON"),
            DeviceChains.ROSTER.map { it.title },
        )
        for (spec in DeviceChains.ROSTER) assertEquals(spec.key, spec.title, DeviceChains.nameOf(spec.key).title)
    }

    @Test
    fun `every built-in test network is named and marked`() {
        val expected = mapOf(
            "nt:bitcoin:ci:bitcoin_testnet" to "Bitcoin Testnet4", "nt:evm:ci:11155111" to "Ethereum Sepolia",
            "nt:evm:ci:97" to "BSC Testnet", "nt:evm:ci:43113" to "Avalanche Fuji", "nt:evm:ci:10200" to "Gnosis Chiado",
            "nt:evm:ci:421614" to "Arbitrum Sepolia", "nt:evm:ci:11155420" to "Optimism Sepolia",
            "nt:evm:ci:84532" to "Base Sepolia", "nt:evm:ci:5042002" to "Arc Testnet", "nt:tron:ci:shasta" to "TRON Shasta",
            "nt:solana:ci:devnet" to "Solana Devnet", "nt:sui:ci:testnet" to "Sui Testnet", "nt:ton:ci:testnet" to "TON Testnet",
        )
        for ((key, title) in expected) assertEquals(key, DeviceChains.ChainName(title, testnet = true), DeviceChains.nameOf(key))
        assertEquals(21, PINNED_TEST_NETWORKS.size)
        for (key in PINNED_TEST_NETWORKS) {
            val name = DeviceChains.nameOf(key)
            assertTrue(key, name.testnet)
            assertFalse("a built-in test network is named by the dictionary: $key", name.title.startsWith(ProtocolText.LRI))
        }
    }

    @Test
    fun `a network only the dictionary knows is named and never marked, whatever the dictionary's flag`() {
        // Geth's dev chain: the dictionary names it and flags it a test network; the manifest has no row for it.
        assertEquals(DeviceChains.ChainName("Geth Testnet", testnet = false), DeviceChains.nameOf("nt:evm:ci:1337"))
        assertEquals(DeviceChains.ChainName("BNB Smart Chain", testnet = false), DeviceChains.nameOf("nt:evm:ci:56"))
    }

    @Test
    fun `the mark follows the key the name is read from`() {
        val sepolia = DeviceChains.ChainName("Ethereum Sepolia", testnet = true)
        assertEquals(sepolia, DeviceChains.nameOf("nt:evm:ci:11155111 "))
        assertEquals(sepolia, DeviceChains.nameOf("urn:mhda:nt:evm:ci:11155111:dt:bip44:dp:m/44'/60'/0'/0/0"))
        assertEquals(DeviceChains.ChainName(ProtocolText.of("?"), testnet = false), DeviceChains.nameOf("eip155:11155111"))
    }

    @Test
    fun `a network the dictionary does not name is its key's halves in an isolate, and a non-key a question mark`() {
        assertEquals(ProtocolText.of("evm / 999999991"), DeviceChains.nameOf("nt:evm:ci:999999991").title)
        // The desktop keys every EVM chain in decimal: a hex spelling is not the chain it encodes.
        assertEquals(ProtocolText.of("evm / 0xaa36a7"), DeviceChains.nameOf("nt:evm:ci:0xaa36a7").title)
        assertEquals(ProtocolText.of("bitcoin / bitcoin_signet"), DeviceChains.nameOf("nt:bitcoin:ci:bitcoin_signet").title)
        assertEquals(ProtocolText.of("?"), DeviceChains.nameOf("eip155:1").title)
        assertFalse(DeviceChains.nameOf("nt:evm:ci:999999991").testnet)
    }

    @Test
    fun `every built-in chain has its coin's ticker and a chain named nowhere none`() {
        for (key in PINNED_TEST_NETWORKS + DeviceChains.ROSTER.map { it.key }) {
            assertTrue(key, !DeviceChains.tickerOf(key).isNullOrBlank())
        }
        // As `data/chains.json` spells them, mainnets off the roster included.
        val pinned = mapOf(
            "nt:evm:ci:1" to "ETH", "nt:evm:ci:56" to "BNB", "nt:evm:ci:137" to "POL", "nt:evm:ci:8453" to "ETH",
            "nt:evm:ci:43114" to "AVAX", "nt:evm:ci:100" to "xDAI", "nt:evm:ci:5042" to "USDC", "nt:evm:ci:146" to "S",
            "nt:evm:ci:11155111" to "ETH", "nt:evm:ci:97" to "BNB", "nt:evm:ci:43113" to "AVAX", "nt:evm:ci:10200" to "xDAI",
            "nt:evm:ci:5042002" to "USDC", "nt:bitcoin:ci:bitcoin" to "BTC", "nt:bitcoin:ci:bitcoin_testnet" to "BTC",
            "nt:tron:ci:mainnet" to "TRX", "nt:tron:ci:shasta" to "TRX", "nt:solana:ci:mainnet" to "SOL",
            "nt:solana:ci:devnet" to "SOL", "nt:sui:ci:mainnet" to "SUI", "nt:sui:ci:testnet" to "SUI",
            "nt:ton:ci:mainnet" to "TON", "nt:ton:ci:testnet" to "TON",
        )
        for ((key, ticker) in pinned) assertEquals(key, ticker, DeviceChains.tickerOf(key))
        assertNull(DeviceChains.tickerOf("nt:evm:ci:424242"))
        assertNull(DeviceChains.tickerOf("nt:evm:ci:0xaa36a7"))
    }

    @Test
    fun `no test network joins the roster the address screens enumerate`() {
        for (spec in DeviceChains.ROSTER) assertFalse(spec.key, spec.key in PINNED_TEST_NETWORKS)
    }
}
