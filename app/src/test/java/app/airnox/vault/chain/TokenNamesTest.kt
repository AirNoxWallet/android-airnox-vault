package app.airnox.vault.chain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The verified tokens by network and contract, as `data/tokens.json` spells them, EVM without case. */
class TokenNamesTest {

    private val usdt = "0xdAC17F958D2ee523a2206206994597C13D831ec7"

    @Test
    fun `a verified token is named by its network and contract, as the pinned dictionary spells it`() {
        assertEquals(TokenName("nt:evm:ci:1", usdt, "USDT", 6), TokenNames.of("nt:evm:ci:1", usdt))
        assertEquals("WBTC", TokenNames.of("nt:tron:ci:mainnet", "TYhWwKpw43ENFWBTGpzLHn3882f2au7SMi")?.symbol)
        assertEquals(8, TokenNames.of("nt:tron:ci:mainnet", "TYhWwKpw43ENFWBTGpzLHn3882f2au7SMi")?.decimals)
        assertEquals("USDC", TokenNames.of("nt:solana:ci:mainnet", "EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v")?.symbol)
        assertEquals("USD₮", TokenNames.of("nt:ton:ci:mainnet", "EQCxE6mUtQJKFnGfaROTKOt1lZbDiiX1kCixRv7Nw2Id_sDs")?.symbol)
        val suiUsdc = "0xdba34672e30cb065b1f93e3ab55318768fd6fef66c15942c9f7cb846e2f900e7::usdc::USDC"
        assertEquals("USDC", TokenNames.of("nt:sui:ci:mainnet", suiUsdc)?.symbol)
    }

    @Test
    fun `the table holds every row of a family with a token standard, not only the default-listed ones`() {
        val path = System.getProperty(DICTIONARY_PROPERTY)
        assertTrue("the test task names the pinned dictionary in $DICTIONARY_PROPERTY", !path.isNullOrEmpty())
        val rows = rowsByFamily(File(path!!).readText())
        assertTrue("the pinned dictionary has EVM rows", (rows["evm"] ?: 0) > 0)
        assertEquals(rows.filterKeys { it in STANDARD_FAMILIES }.values.sum(), PINNED_TOKENS.size)
        val cvx = "0x4e3FBD56CD56c3e72c1403e103b45Db9da5B9D2B"
        assertEquals(TokenName("nt:evm:ci:1", cvx, "CVX", 18), TokenNames.of("nt:evm:ci:1", cvx))
    }

    @Test
    fun `a symbol with a qualifier is named in full, apart from the token it qualifies`() {
        assertEquals("LINK (bridged)", TokenNames.of("nt:evm:ci:59144", "0x5B16228B94b68C7cE33AF2ACc5663eBdE4dCFA2d")?.symbol)
        assertEquals("LINK", TokenNames.of("nt:evm:ci:59144", "0xa18152629128738a5c081eb226335FEd4B9C95e9")?.symbol)
        assertEquals("WBTC (Portal)", TokenNames.of("nt:solana:ci:mainnet", "3NZ9JMVBmGAqocybic2c7LQCJScmgsAZ6vQqTDzcqmJh")?.symbol)
        val suiWormholeUsdc = "0x5d4b302506645c37ff133b98c4b50a5ae14841659738d6d733d59d0d217a93bf::coin::COIN"
        assertEquals("wUSDC (Wormhole)", TokenNames.of("nt:sui:ci:mainnet", suiWormholeUsdc)?.symbol)
    }

    @Test
    fun `an EVM contract compares without case and every other family exactly`() {
        assertEquals("USDT", TokenNames.of("nt:evm:ci:1", usdt.lowercase())?.symbol)
        assertEquals("USDT", TokenNames.of("nt:evm:ci:1", "0x" + usdt.drop(2).uppercase())?.symbol)
        assertNull(TokenNames.of("nt:tron:ci:mainnet", "TYhWwKpw43ENFWBTGpzLHn3882f2au7SMi".lowercase()))
        assertNull(TokenNames.of("nt:solana:ci:mainnet", "EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v".uppercase()))
    }

    @Test
    fun `a contract is unknown on a network the list does not hold it for`() {
        assertNull("another network's copy", TokenNames.of("nt:evm:ci:56", usdt))
        assertNull("a network the pin does not hold", TokenNames.of("nt:evm:ci:424242", usdt))
        assertNull("a Sui package is not its coin type", TokenNames.of("nt:sui:ci:mainnet", "0xdba34672e30cb065b1f93e3ab55318768fd6fef66c15942c9f7cb846e2f900e7"))
        assertNull(TokenNames.of("nt:evm:ci:1", "0x71C7656EC7ab88b098defB751B7401B5f6d8976F"))
        assertNull(TokenNames.of("nt:evm:ci:1", ""))
    }

    // The rows of each top-level family of [json]: a family is an array of objects, each with one "chain_id" key.
    // Strings are skipped whole, so a quote or a bracket inside a symbol is never taken for structure.
    private fun rowsByFamily(json: String): Map<String, Int> {
        val rows = mutableMapOf<String, Int>()
        var depth = 0
        var family = ""
        var i = 0
        while (i < json.length) {
            when (json[i]) {
                '{', '[' -> depth++
                '}', ']' -> depth--
                '"' -> {
                    val start = ++i
                    while (json[i] != '"') i += if (json[i] == '\\') 2 else 1
                    val text = json.substring(start, i)
                    var next = i + 1
                    while (json[next].isWhitespace()) next++
                    if (json[next] == ':' && depth == 1) family = text
                    if (json[next] == ':' && depth == 3 && text == "chain_id") rows.merge(family, 1, Int::plus)
                }
            }
            i++
        }
        return rows
    }

    private companion object {
        const val DICTIONARY_PROPERTY = "airnox.tokenDictionary"

        // The core's family to token standard table: a family outside it is skipped by the reader and the generator.
        val STANDARD_FAMILIES = setOf("evm", "solana", "tron", "sui", "ton")
    }
}
