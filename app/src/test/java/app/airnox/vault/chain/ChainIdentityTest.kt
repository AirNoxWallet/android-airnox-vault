package app.airnox.vault.chain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Unit tests for the shared chain-identity vocabulary (the exact mhda wire tokens + canonical key form). */
class ChainIdentityTest {
    @Test
    fun `chain key composes in canonical mhda form`() {
        assertEquals("nt:evm:ci:1", Chain(NetworkType.EVM, "1").key())
        assertEquals("nt:evm:ci:42161", Chain(NetworkType.EVM, "42161").key())
        assertEquals("nt:bitcoin:ci:bitcoin", Chain(NetworkType.BITCOIN, "bitcoin").key())
        assertEquals("nt:tron:ci:mainnet", Chain(NetworkType.TRON, "mainnet").key())
    }

    @Test
    fun `network tokens are the exact mhda wire tokens`() {
        assertEquals("bitcoin", NetworkType.BITCOIN.token)
        assertEquals("evm", NetworkType.EVM.token)
        assertEquals("tron", NetworkType.TRON.token)
        assertEquals("solana", NetworkType.SOLANA.token)
        assertEquals("sui", NetworkType.SUI.token)
        assertEquals("ton", NetworkType.TON.token)
    }

    @Test
    fun `derivation tokens are the exact mhda tokens`() {
        assertEquals("root", DerivationType.ROOT.token)
        assertEquals("bip44", DerivationType.BIP44.token)
        assertEquals("bip84", DerivationType.BIP84.token)
        assertEquals("bip86", DerivationType.BIP86.token)
        assertEquals("slip10", DerivationType.SLIP10.token)
    }

    @Test
    fun `a chain key names its network`() {
        assertEquals(NetworkType.EVM, NetworkType.ofChainKey("nt:evm:ci:1"))
        assertEquals(NetworkType.EVM, NetworkType.ofChainKey("nt:evm:ci:42161"))
        assertEquals(NetworkType.BITCOIN, NetworkType.ofChainKey("nt:bitcoin:ci:bitcoin_testnet"))
        assertEquals(NetworkType.TRON, NetworkType.ofChainKey("nt:tron:ci:mainnet"))
        assertEquals(NetworkType.SOLANA, NetworkType.ofChainKey("nt:solana:ci:devnet"))
        assertEquals(NetworkType.SUI, NetworkType.ofChainKey("nt:sui:ci:testnet"))
        assertEquals(NetworkType.TON, NetworkType.ofChainKey("nt:ton:ci:testnet"))
        // Every network this app composes a key for reads back as itself.
        for (network in NetworkType.entries) {
            assertEquals(network, NetworkType.ofChainKey(Chain(network, "x").key()))
        }
    }

    @Test
    fun `anything that is not a chain key of a network this app targets names none`() {
        assertNull(NetworkType.ofChainKey(""))
        assertNull(NetworkType.ofChainKey("nt:btc:ci:mainnet")) // not the mhda token
        assertNull(NetworkType.ofChainKey("nt:evm:ci:")) // no chain id
        assertNull(NetworkType.ofChainKey("nt:evm:1")) // no ci segment
        assertNull(NetworkType.ofChainKey("nt:EVM:ci:1")) // tokens are exact
        assertNull(NetworkType.ofChainKey(" nt:evm:ci:1"))
        assertNull(NetworkType.ofChainKey("urn:mhda:nt:evm:ci:1")) // a URN is not a chain key
        assertNull(NetworkType.ofChainKey("nt:evmx:ci:1"))
    }
}
