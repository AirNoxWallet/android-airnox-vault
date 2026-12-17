package app.airnox.vault.chain

import app.airnox.vault.text.ProtocolText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The pinned network dictionary's names under the core's display rule, the one the desktop shows. */
class NetworkNamesTest {

    @Test
    fun `a network the dictionary names shows its name, on the roster or off it`() {
        assertEquals("Ethereum", NetworkNames.display("nt:evm:ci:1"))
        assertEquals("TRON", NetworkNames.display("nt:tron:ci:mainnet"))
        assertEquals("BNB Smart Chain", NetworkNames.display("nt:evm:ci:56"))
        assertEquals("Bitcoin Testnet4", NetworkNames.display("nt:bitcoin:ci:bitcoin_testnet"))
        assertEquals("Ethereum", NetworkNames.nameOf("nt:evm:ci:1"))
        assertEquals("Ethereum", NetworkNames.label("nt:evm:ci:1"))
        assertEquals(ProtocolText.caption("Ethereum"), NetworkNames.inSentence("nt:evm:ci:1"))
    }

    @Test
    fun `a key is canonicalised as it is split, and a non-key has none`() {
        assertEquals("nt:evm:ci:11155111", NetworkNames.keyOf("nt:evm:ci:11155111 "))
        assertEquals("nt:evm:ci:1", NetworkNames.keyOf("urn:mhda:nt:evm:ci:1:dt:bip44:dp:m/44'/60'/0'/0/0"))
        assertNull(NetworkNames.keyOf("eip155:1"))
        assertEquals(ProtocolText.of("evm / 999999991"), NetworkNames.inSentence("nt:evm:ci:999999991"))
        assertEquals(ProtocolText.of("?"), NetworkNames.inSentence("eip155:1"))
    }

    @Test
    fun `a network it does not name shows the key's two halves, isolated on a screen`() {
        assertEquals("evm / 999999991", NetworkNames.display("nt:evm:ci:999999991"))
        assertEquals("foo / bar", NetworkNames.display("nt:foo:ci:bar"))
        val ci64 = "c".repeat(64)
        assertEquals("foo / $ci64", NetworkNames.display("nt:foo:ci:$ci64"))
        assertNull(NetworkNames.nameOf("nt:evm:ci:999999991"))
        assertEquals(ProtocolText.of("evm / 999999991"), NetworkNames.label("nt:evm:ci:999999991"))
    }

    @Test
    fun `a string that is not a chain key shows a question mark and never itself`() {
        val raw = listOf(
            "not a key", "", "nt:", "nt:evm", "nt:evm:ci:", "evm / 1", "xnt:evm:ci:1", "nt::ci:1", "Ethereum",
            "nt:fo o:ci:bar", "nt:foo:ci:b ar", "nt:foo:ci:b‮ar", "nt:fo⁦o:ci:bar", "nt:foo:ci:bär",
            "nt:foo:ci:b\u0001r", "nt:foo:ci:b?r", "nt:foo:ci:b#r", "nt:foo\u007F:ci:bar", "nt:foo:ci:${"c".repeat(65)}",
            "nt:${"f".repeat(65)}:ci:bar", " nt:foo:ci:bar", "eip155:1",
        )
        for (text in raw) {
            assertEquals(text, NetworkNames.NOT_A_CHAIN_KEY, NetworkNames.display(text))
            assertNull(text, NetworkNames.nameOf(text))
            assertEquals(text, ProtocolText.of("?"), NetworkNames.label(text))
        }
    }

    @Test
    fun `an address URN shows its chain, never its address as a chain id`() {
        assertEquals("Ethereum", NetworkNames.display("urn:mhda:nt:evm:ci:1:dt:bip44:dp:m/44'/60'/0'/0/0:wi:73c5da0a03d2d080"))
        assertEquals("evm / 999999991", NetworkNames.display("urn:mhda:nt:evm:ci:999999991:dt:bip44:dp:m/44'/60'/0'/0/0"))
        assertEquals(
            "evm / 999999991",
            NetworkNames.display("nt:evm:ci:999999991:aa:0xdAC17F958D2ee523a2206206994597C13D831ec7"),
        )
        // The chain id is the one after the family, not a `:ci:` that comes before it.
        assertEquals("Ethereum", NetworkNames.display("a:ci:2:nt:evm:ci:1"))
    }

    @Test
    fun `a canonical key with whitespace around it is read as mhda reads it, an unregistered family's is not`() {
        assertEquals("Ethereum", NetworkNames.display(" nt:evm:ci:1\t"))
        assertEquals("Ethereum", NetworkNames.display("nt:evm:ci:1\n"))
        assertEquals("?", NetworkNames.display(" nt:foo:ci:bar"))
        // Only ASCII whitespace: a no-break space is part of the string, and the markers then find no `nt:` to split by.
        assertEquals("?", NetworkNames.display("\u00A0nt:evm:ci:1"))
        // A padded key with more components is not canonical, and its `nt:` follows neither the start nor a ':'.
        assertEquals("?", NetworkNames.display(" nt:evm:ci:1:aa:0x1"))
        // mhda takes only URN characters in a chain id, so a padded key with any other is not canonical either.
        assertEquals("evm / a%b", NetworkNames.display("nt:evm:ci:a%b"))
        assertEquals("?", NetworkNames.display(" nt:evm:ci:a%b"))
        assertEquals("?", NetworkNames.display("nt:evm:ci:a|b\t"))
        // mhda refuses the upper-case spelling, so the markers split it, and the dictionary has no such family.
        assertEquals("EVM / 1", NetworkNames.display("nt:EVM:ci:1"))
    }

    @Test
    fun `the table holds every row of the pinned dictionary`() {
        val path = System.getProperty(DICTIONARY_PROPERTY)
        assertTrue("the test task names the pinned dictionary in $DICTIONARY_PROPERTY", !path.isNullOrEmpty())
        val rows = Regex("\"chain_id\"\\s*:").findAll(File(path!!).readText()).count()
        assertTrue("the pinned dictionary has rows", rows > 2000)
        assertEquals(rows, NetworkNames.size)
        assertEquals("Ethereum", NetworkNames.display("nt:evm:ci:1"))
        assertEquals("TON Testnet", NetworkNames.display("nt:ton:ci:testnet"))
        assertEquals("Solana Devnet", NetworkNames.display("nt:solana:ci:devnet"))
        assertEquals("Sui", NetworkNames.display("nt:sui:ci:mainnet"))
    }

    private companion object {
        const val DICTIONARY_PROPERTY = "airnox.networkDictionary"
    }
}
