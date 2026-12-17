package app.airnox.vault.chain

import app.airnox.vault.chain.HumanHashInput.Canonical
import app.airnox.vault.chain.HumanHashInput.Kind
import app.airnox.vault.chain.HumanHashInputVectors.ACCEPTED
import app.airnox.vault.chain.HumanHashInputVectors.EQUAL_SPELLINGS
import app.airnox.vault.chain.HumanHashInputVectors.REFUSED
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** [HumanHashInput] against vectors computed without it ([HumanHashInputVectors]): one input per address, one
 * input for every spelling of an address, and none for a string that does not parse. */
class HumanHashInputTest {

    @Test
    fun `every accepted address gives its independently computed input`() {
        val misses = ACCEPTED.mapNotNull { v ->
            val got = HumanHashInput.of(v.family, v.address)
            if (got != null && got.kind == v.kind && hex(got.bytes()) == v.hex) {
                null
            } else {
                "${v.family} ${v.address} (${v.source}): want ${v.kind} ${v.hex}, got $got"
            }
        }
        assertTrue(misses.joinToString("\n", "${misses.size} of ${ACCEPTED.size} missed:\n"), misses.isEmpty())
    }

    @Test
    fun `every spelling of one address gives one input`() {
        val misses = EQUAL_SPELLINGS.flatMap { group ->
            group.spellings.mapNotNull { spelling ->
                val got = HumanHashInput.of(group.family, spelling)
                if (got != null && got.kind == group.kind && hex(got.bytes()) == group.hex) {
                    null
                } else {
                    "${group.family} $spelling (${group.source}): want ${group.kind} ${group.hex}, got $got"
                }
            }
        }
        val total = EQUAL_SPELLINGS.sumOf { it.spellings.size }
        assertTrue(misses.joinToString("\n", "${misses.size} of $total missed:\n"), misses.isEmpty())
    }

    @Test
    fun `every malformed or foreign string is refused`() {
        val misses = REFUSED.mapNotNull { v ->
            HumanHashInput.of(v.family, v.address)?.let { "${v.family} ${v.address} (${v.reason}): got $it" }
        }
        assertTrue(misses.joinToString("\n", "${misses.size} of ${REFUSED.size} parsed:\n"), misses.isEmpty())
    }

    @Test
    fun `the tables cover every family`() {
        val families = NetworkType.entries.toSet()
        assertEquals(families, ACCEPTED.map { it.family }.toSet())
        assertEquals(families, REFUSED.map { it.family }.toSet())
        // Every family whose format has more than one spelling of an address has a group that must agree.
        assertEquals(
            setOf(NetworkType.EVM, NetworkType.SUI, NetworkType.TON, NetworkType.BITCOIN),
            EQUAL_SPELLINGS.map { it.family }.toSet(),
        )
    }

    @Test
    fun `bitcoin is fed as text and every other family as bytes`() {
        for (v in ACCEPTED) {
            val want = if (v.family == NetworkType.BITCOIN) Kind.TEXT else Kind.BINARY
            assertEquals("${v.family} ${v.address}", want, HumanHashInput.of(v.family, v.address)?.kind)
        }
    }

    @Test
    fun `a bitcoin input is bech32 lower-cased and base58 as written`() {
        val bitcoin = ACCEPTED.filter { it.family == NetworkType.BITCOIN }
        assertTrue(bitcoin.any { it.address.startsWith("BC1") })
        assertTrue(bitcoin.any { it.address.first() in "13mn2" })
        for (v in bitcoin) {
            val lower = v.address.lowercase()
            val bech32 = lower.startsWith("bc1") || lower.startsWith("tb1") || lower.startsWith("bcrt1")
            val text = if (bech32) lower else v.address
            assertArrayEquals(v.address, text.toByteArray(Charsets.UTF_8), HumanHashInput.of(v.family, v.address)!!.bytes())
        }
    }

    @Test
    fun `each family's input has its fixed size`() {
        val size = mapOf(
            NetworkType.EVM to 20,
            NetworkType.TRON to 21,
            NetworkType.TON to 36,
            NetworkType.SOLANA to 32,
            NetworkType.SUI to 32,
        )
        for (v in ACCEPTED.filter { it.family != NetworkType.BITCOIN }) {
            assertEquals("${v.family} ${v.address}", size.getValue(v.family), HumanHashInput.of(v.family, v.address)!!.bytes().size)
        }
    }

    @Test
    fun `a TON workchain is a signed int32 in front of the account id`() {
        val account = "ab".repeat(32)
        val masterchain = HumanHashInput.of(NetworkType.TON, "-1:$account")!!.bytes()
        assertEquals("ffffffff$account", hex(masterchain))
        val basechain = HumanHashInput.of(NetworkType.TON, "0:$account")!!.bytes()
        assertEquals("00000000$account", hex(basechain))
        assertEquals("ffffff80$account", hex(HumanHashInput.of(NetworkType.TON, "-128:$account")!!.bytes()))
        assertEquals("0000007f$account", hex(HumanHashInput.of(NetworkType.TON, "127:$account")!!.bytes()))
    }

    @Test
    fun `the family is the caller's, so one string can mean two addresses`() {
        // Forty hex digits are an EVM address and also a short Sui one: which one a string names is the chain's
        // decision, never the parser's guess.
        val evmSpelling = ACCEPTED.first { it.family == NetworkType.EVM }.address
        val evm = HumanHashInput.of(NetworkType.EVM, evmSpelling)!!
        val sui = HumanHashInput.of(NetworkType.SUI, evmSpelling)!!
        assertEquals(20, evm.bytes().size)
        assertEquals(32, sui.bytes().size)
        assertNotEquals(evm, sui)
        assertEquals("000000000000000000000000" + hex(evm.bytes()), hex(sui.bytes()))
    }

    @Test
    fun `text and binary inputs with the same bytes are different inputs`() {
        val bytes = byteArrayOf(0x74, 0x62, 0x31)
        assertNotEquals(Canonical(Kind.TEXT, bytes), Canonical(Kind.BINARY, bytes))
        assertEquals(Canonical(Kind.BINARY, bytes), Canonical(Kind.BINARY, bytes.copyOf()))
        assertEquals(Canonical(Kind.BINARY, bytes).hashCode(), Canonical(Kind.BINARY, bytes.copyOf()).hashCode())
    }

    @Test
    fun `the bytes are copied both ways`() {
        val v = ACCEPTED.first { it.family == NetworkType.SOLANA }
        val input = HumanHashInput.of(v.family, v.address)!!
        input.bytes().fill(0)
        assertEquals(v.hex, hex(input.bytes()))

        val source = byteArrayOf(1, 2, 3)
        val canonical = Canonical(Kind.BINARY, source)
        source.fill(0)
        assertEquals("010203", hex(canonical.bytes()))
    }

    @Test(timeout = 10_000)
    fun `an overlong string is refused`() {
        val n = 1_000_000
        for (family in NetworkType.entries) {
            assertNull(HumanHashInput.of(family, "1".repeat(n)))
            assertNull(HumanHashInput.of(family, "0x" + "0".repeat(n)))
            assertNull(HumanHashInput.of(family, "0:" + "0".repeat(n)))
            assertNull(HumanHashInput.of(family, "bc1" + "q".repeat(n)))
            assertNull(HumanHashInput.of(family, "E".repeat(n)))
        }
    }

    @Test
    fun `no string makes it throw, and what it accepts has its family's shape`() {
        // Every character a parser here branches on, plus the near misses: the base58 exclusions, a bech32
        // separator, both base64 alphabets and padding, a workchain colon and sign, whitespace and non-ASCII
        // digits that a Unicode-aware digit parser would read as 0.
        val alphabet = "0123456789abcdefABCDEFxXqpzry9gtvdwsjnkhcemual1OIlQTEUk-_+/=:* \n٠０é"
        val random = Random(0x5eed)
        var accepted = 0
        repeat(40_000) {
            val family = NetworkType.entries[random.nextInt(NetworkType.entries.size)]
            val length = random.nextInt(0, 100)
            val s = buildString { repeat(length) { append(alphabet[random.nextInt(alphabet.length)]) } }
            val got = HumanHashInput.of(family, s) ?: return@repeat
            accepted++
            when (family) {
                NetworkType.BITCOIN -> assertEquals(s, Kind.TEXT, got.kind)
                else -> assertEquals(s, Kind.BINARY, got.kind)
            }
        }
        // Mutating a real address one character at a time must never throw either, and a survivor keeps the
        // family's size.
        for (v in ACCEPTED) {
            for (i in v.address.indices) {
                for (c in "0Ol1qQ-_+/:x") {
                    val s = v.address.substring(0, i) + c + v.address.substring(i + 1)
                    val got = HumanHashInput.of(v.family, s) ?: continue
                    assertEquals(s, v.kind, got.kind)
                    if (v.kind == Kind.BINARY) assertEquals(s, v.hex.length / 2, got.bytes().size)
                }
            }
        }
        // Random strings over this alphabet almost never parse; the count is printed, not pinned.
        println("random strings accepted: $accepted")
    }

    @Test
    fun `a chain key picks the family, and a key this app does not target gives none`() {
        for (v in ACCEPTED) {
            val chainKey = Chain(v.family, "x").key()
            assertEquals("${v.family} ${v.address}", HumanHashInput.of(v.family, v.address), HumanHashInput.ofChainKey(chainKey, v.address))
        }
        val evm = ACCEPTED.first { it.family == NetworkType.EVM }.address
        assertNull(HumanHashInput.ofChainKey("nt:btc:ci:mainnet", evm))
        assertNull(HumanHashInput.ofChainKey("", evm))
        // The chain key decides, never the string: an EVM spelling under a Sui key is a Sui input.
        assertEquals(HumanHashInput.of(NetworkType.SUI, evm), HumanHashInput.ofChainKey("nt:sui:ci:mainnet", evm))
    }

    @Test
    fun `a canonical input prints its kind and bytes`() {
        val v = ACCEPTED.first { it.family == NetworkType.TRON }
        assertNotNull(HumanHashInput.of(v.family, v.address))
        assertEquals("Canonical(BINARY, ${v.hex})", HumanHashInput.of(v.family, v.address).toString())
    }

    private fun hex(bytes: ByteArray): String = buildString(bytes.size * 2) {
        for (b in bytes) {
            append(HEX_DIGITS[(b.toInt() shr 4) and 0x0f])
            append(HEX_DIGITS[b.toInt() and 0x0f])
        }
    }

    private companion object {
        const val HEX_DIGITS = "0123456789abcdef"
    }
}
