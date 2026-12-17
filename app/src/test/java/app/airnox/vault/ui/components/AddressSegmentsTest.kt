package app.airnox.vault.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The address block's arithmetic: the prefix cell ("0x", a Bitcoin bech32 "bc1q"), the groups of four, the
 * highlighted ends, how many go on a line, where each cell starts, and what a copy and a screen reader get. */
class AddressSegmentsTest {

    private val vectors = mapOf(
        "EVM, 42" to "0xC33174305b192e3f1FB81d08E72d74E3A0B0455D",
        "Bitcoin bech32, 42" to "tb1qv4tqscfwjggmuky2dahtl3tk3827s7ltmtywgk",
        "Bitcoin bech32, 62" to "bc1qrp33g0q5c5txsp9arysrx4k6zdkfs4nce4xj0gdcccefvpysxf3qccfmv3",
        "Solana, 32" to "11111111111111111111111111111111",
        "Solana, 44" to "8C3X7BTyfm6Vde74kxDJmRL47XGW2tsiXQF3kGvYdi11",
        "TON, 48" to "EQB6enp6enp6enp6enp6enp6enp6enp6enp6enp6enp6egwK",
        "Sui, 66" to "0x64072793e9b7e386427c1226fa38bca809b409c0aa2216bac53ad2f57377dfd9",
        "Tron, 34" to "TKzxdSv2FZKQrEqkKVgp5DcwEXBEKMg2Ax",
    )

    @Test
    fun `an EVM or Sui address is its 0x in a cell of its own, then its hex in groups of four with no short tail`() {
        val hexGroups = mapOf("EVM, 42" to 10, "Sui, 66" to 16)
        hexGroups.forEach { (name, count) ->
            val address = vectors.getValue(name)
            val cells = addressGroups(address)
            assertEquals(name, address, cells.joinToString(""))
            assertEquals(name, "0x", cells.first())
            assertEquals(name, count, cells.size - 1)
            assertTrue(name, cells.drop(1).all { it.length == ADDRESS_GROUP_SIZE })
            assertEquals(name, AddressInk.PREFIX, addressCells(address).first().runs.single().ink)
        }
        assertEquals(listOf("0x", "C331", "7430", "5b"), addressGroups("0xC33174305b"))
        assertEquals(listOf("0x", "C331", "7430"), addressGroups("0xC3317430"))
        assertEquals(listOf("0x"), addressGroups("0x"))
        assertEquals(emptyList<String>(), addressGroups(""))
    }

    @Test
    fun `any other address cuts into groups of four from its first character that rejoin to it exactly`() {
        val lengths = mapOf(32 to 8, 44 to 11, 48 to 12, 34 to 9)
        val noPrefix = vectors.filterKeys { it != "EVM, 42" && it != "Sui, 66" && !it.startsWith("Bitcoin bech32") }
        noPrefix.forEach { (name, address) ->
            val groups = addressGroups(address)
            assertEquals(name, address, groups.joinToString(""))
            assertEquals(name, lengths.getValue(address.length), groups.size)
            assertTrue(name, groups.dropLast(1).all { it.length == ADDRESS_GROUP_SIZE })
            assertEquals(name, address.length - (groups.size - 1) * ADDRESS_GROUP_SIZE, groups.last().length)
            assertTrue(name, addressCells(address).flatMap { it.runs }.none { it.ink == AddressInk.PREFIX })
        }
        // A "0" that is not followed by "x" is no prefix (a TON raw address starts "0:").
        assertEquals(listOf("0:b6", "enp6"), addressGroups("0:b6enp6"))
        assertEquals(listOf("0XC3", "3174"), addressGroups("0XC33174"))
    }

    /** [address]'s cells as the runs drawn: each run's text and ink, cell by cell. */
    private fun inks(address: String): List<List<Pair<String, AddressInk>>> =
        addressCells(address).map { cell -> cell.runs.map { it.text to it.ink } }

    /** [address]'s highlighted characters, both ends joined. */
    private fun highlightedOf(address: String): String =
        addressCells(address).flatMap { it.runs }.filter { it.ink == AddressInk.HIGHLIGHT }.joinToString("") { it.text }

    private val p = AddressInk.PREFIX
    private val h = AddressInk.HIGHLIGHT
    private val n = AddressInk.PLAIN
    private val e = AddressInk.ESCAPE

    @Test
    fun `the first and the last eight characters after the prefix are highlighted`() {
        assertEquals(
            listOf(
                listOf("0x" to p), listOf("C331" to h), listOf("7430" to h),
                listOf("5b19" to n), listOf("2e3f" to n), listOf("1FB8" to n), listOf("1d08" to n), listOf("E72d" to n),
                listOf("74E3" to n), listOf("A0B0" to h), listOf("455D" to h),
            ),
            inks(vectors.getValue("EVM, 42")),
        )
        val sui = inks(vectors.getValue("Sui, 66"))
        assertEquals(listOf(h, h, n, n, n, n, n, n, n, n, n, n, n, n, h, h), sui.drop(1).map { it.single().second })
        // Bitcoin's last group is short, so its highlighted end starts inside a group.
        assertEquals(
            listOf(
                listOf("tb1q" to p), listOf("v4tq" to h), listOf("scfw" to h), listOf("jggm" to n), listOf("uky2" to n),
                listOf("daht" to n), listOf("l3tk" to n), listOf("3827" to n), listOf("s7" to n, "lt" to h),
                listOf("mtyw" to h), listOf("gk" to h),
            ),
            inks(vectors.getValue("Bitcoin bech32, 42")),
        )
        vectors.forEach { (name, address) ->
            val prefix = listOf("0x", "bc1q", "tb1q").firstOrNull { address.startsWith(it) }.orEmpty()
            val body = address.removePrefix(prefix)
            val highlighted = highlightedOf(address)
            assertEquals(name, body.take(ADDRESS_HIGHLIGHT_LENGTH) + body.takeLast(ADDRESS_HIGHLIGHT_LENGTH), highlighted)
        }
    }

    private val bech32 = mapOf(
        "P2WPKH, 42" to "bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4",
        "P2WSH, 62" to "bc1qrp33g0q5c5txsp9arysrx4k6zdkfs4nce4xj0gdcccefvpysxf3qccfmv3",
        "P2TR, 62" to "bc1p5cyxnuxmeuwuvkwfem96lqzszd02n6xdcjrs20cac6yqjjwudpxqkedrcr",
        "testnet P2WPKH, 42" to "tb1qv4tqscfwjggmuky2dahtl3tk3827s7ltmtywgk",
        "testnet P2TR, 62" to "tb1pqqqqp399et2xygdj5xreqhjjvcmzhxw4aywxecjdzew6hylgvsesf3hn0c",
        "capitals, 42" to "BC1QW508D6QEJXTDG4Y5R3ZARVARY0C5XW7KV8F3T4",
        // Every character of the bech32 data charset, in each case.
        "charset, 42" to "bc1qqpzry9x8gf2tvdw0s3jn54khce6mua7lqqqqqq",
        "charset capitals, 42" to "TB1PQPZRY9X8GF2TVDW0S3JN54KHCE6MUA7LQQQQQQ",
    )

    /** [address] as a block would draw it without a prefix cell: groups of four from its first character. */
    private fun withoutPrefix(address: String): List<List<Pair<String, AddressInk>>> {
        val count = address.length
        return address.chunked(ADDRESS_GROUP_SIZE).mapIndexed { g, group ->
            group.mapIndexed { k, c ->
                val i = g * ADDRESS_GROUP_SIZE + k
                c to if (i < ADDRESS_HIGHLIGHT_LENGTH || i >= count - ADDRESS_HIGHLIGHT_LENGTH) h else n
            }.fold(mutableListOf<Pair<String, AddressInk>>()) { runs, (c, ink) ->
                if (runs.isNotEmpty() && runs.last().second == ink) runs[runs.size - 1] = runs.last().first + c to ink
                else runs += c.toString() to ink
                runs
            }
        }
    }

    @Test
    fun `a Bitcoin bech32 address is its prefix in a faint cell of its own, then its groups of four`() {
        bech32.forEach { (name, address) ->
            val cells = addressCells(address)
            assertEquals(name, address, cells.joinToString("") { it.text })
            assertEquals(name, listOf(address.take(4) to p), inks(address).first())
            assertEquals(name, if (address.length == 42) 11 else 16, cells.size)
            assertTrue(name, cells.drop(1).dropLast(1).all { it.text.length == ADDRESS_GROUP_SIZE })
            assertEquals(name, 2, cells.last().text.length)
            assertEquals(name, address, addressClip(address))
            assertEquals(name, address.take(4), spokenGroups(address).substringBefore(SPOKEN_SEPARATOR))
            val highlighted = highlightedOf(address)
            assertEquals(name, address.substring(4, 12) + address.takeLast(ADDRESS_HIGHLIGHT_LENGTH), highlighted)
        }
        assertEquals(
            listOf(
                listOf("bc1p" to p), listOf("5cyx" to h), listOf("nuxm" to h), listOf("euwu" to n), listOf("vkwf" to n),
                listOf("em96" to n), listOf("lqzs" to n), listOf("zd02" to n), listOf("n6xd" to n), listOf("cjrs" to n),
                listOf("20ca" to n), listOf("c6yq" to n), listOf("jjwu" to n), listOf("dp" to n, "xq" to h),
                listOf("kedr" to h), listOf("cr" to h),
            ),
            inks(bech32.getValue("P2TR, 62")),
        )
    }

    @Test
    fun `a bech32 prefix takes its cell from 14 to 90 characters, BIP 173's bounds`() {
        val body = "qpzry9x8gf2tvdw0s3jn54khce6mua7l".repeat(3)
        listOf(14, 90).forEach { length ->
            val address = ("bc1q" + body).take(length)
            assertEquals("$length", listOf("bc1q" to p), inks(address).first())
            val highlighted = highlightedOf(address)
            assertEquals("$length", address.substring(4, 12), highlighted.take(ADDRESS_HIGHLIGHT_LENGTH))
        }
        listOf(13, 91).forEach { length ->
            val address = ("bc1q" + body).take(length)
            assertEquals("$length", withoutPrefix(address), inks(address))
        }
    }

    @Test
    fun `legacy Bitcoin and anything that is no bech32 Bitcoin address keep the grouping with no prefix`() {
        val p2wpkh = bech32.getValue("P2WPKH, 42")
        listOf(
            "1BvBMSEYstWetqTFn5Au4m4GFg7xJaNVN2", // P2PKH
            "3J98t1WpEZ73CNmQviecrnyiWrnqRhWNLy", // P2SH
            "bc1Qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4", // mixed case in the prefix
            "Bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4",
            "bc1qW508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4", // mixed case in the body
            "BC1Qw508D6QEJXTDG4Y5R3ZARVARY0C5XW7KV8F3T4",
            "bc1zw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4", // a witness version other than 0 and 1
            "ltc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t", // another network's human-readable part
            "bcrt1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t",
        ).forEach { address -> assertEquals(address, withoutPrefix(address), inks(address)) }
        // A character outside the data charset anywhere after the prefix.
        listOf('b', 'i', 'o', '1', 'B', '-').forEach { c ->
            val address = p2wpkh.substring(0, 20) + c + p2wpkh.substring(21)
            assertEquals(address, withoutPrefix(address), inks(address))
        }
        // An escape ends the bech32 reading too; it keeps its own cell and ink as for any address.
        val escaped = p2wpkh.substring(0, 20) + "\u200B" + p2wpkh.substring(20)
        assertTrue(addressCells(escaped).flatMap { it.runs }.none { it.ink == p })
        assertEquals(listOf("bc1q" to h), inks(escaped).first())
        assertTrue(inks(escaped).contains(listOf("U+200B" to e)))
    }

    @Test
    fun `an address too short for two ends apart is highlighted where they meet`() {
        assertEquals(listOf(listOf("0x" to p), listOf("0123" to h), listOf("4567" to h), listOf("89ab" to h), listOf("cdef" to h)), inks("0x0123456789abcdef"))
        assertEquals(
            listOf(listOf("0x" to p), listOf("0123" to h), listOf("4567" to h), listOf("8" to n, "9ab" to h), listOf("cdef" to h), listOf("0" to h)),
            inks("0x0123456789abcdef0"),
        )
        assertEquals(listOf(listOf("abc" to h)), inks("abc"))
    }

    @Test
    fun `an escape keeps its own ink inside a highlighted end, and counts as one character`() {
        // 20 characters after the prefix: the zero-width space is the fifth (highlighted), the override the twelfth.
        assertEquals(
            listOf(
                listOf("0x" to p), listOf("C331" to h), listOf("U+200B" to e), listOf("743" to h, "0" to n), listOf("13" to n),
                listOf("U+202E" to e), listOf("c263" to h), listOf("7278" to h),
            ),
            inks("0xC331\u200B743013\u202Ec2637278"),
        )
        assertEquals(listOf(listOf("U+200B" to e), listOf("0x09" to h)), inks("\u200B0x09"))
    }

    @Test
    fun `a character no address has takes a cell of its own as its escape, never drawn as itself`() {
        val cases = mapOf(
            "zero-width space" to ("0x09\u200B7Fe4" to listOf("0x", "09", "U+200B", "7Fe4")),
            "zero-width joiner, mid-group" to ("0x0\u200D97Fe" to listOf("0x", "0", "U+200D", "97Fe")),
            "right-to-left override" to ("0x\u202EC331" to listOf("0x", "U+202E", "C331")),
            "left-to-right isolate" to ("\u20660x09" to listOf("U+2066", "0x09")),
            "combining mark" to ("0x0e\u0301ab" to listOf("0x", "0e", "U+0301", "ab")),
            "surrogate pair, one character" to ("0x\uD83D\uDE0009" to listOf("0x", "U+1F600", "09")),
            "lone high surrogate" to ("0x\uD83D09" to listOf("0x", "U+D83D", "09")),
            "lone low surrogate" to ("0x\uDE0009" to listOf("0x", "U+DE00", "09")),
            "Cyrillic a, a homoglyph" to ("0x\u04307Fe4" to listOf("0x", "U+0430", "7Fe4")),
            "Latin-1 letter" to ("0x\u00E97Fe4" to listOf("0x", "U+00E9", "7Fe4")),
            "space" to ("0x09 7Fe4" to listOf("0x", "09", "U+0020", "7Fe4")),
            "no-break space" to ("0x09\u00A07Fe4" to listOf("0x", "09", "U+00A0", "7Fe4")),
            "control" to ("0x09\u00007Fe4" to listOf("0x", "09", "U+0000", "7Fe4")),
            "delete" to ("0x09\u007F7Fe4" to listOf("0x", "09", "U+007F", "7Fe4")),
            "two in a row" to ("0x\u200B\u200B09" to listOf("0x", "U+200B", "U+200B", "09")),
            "left-to-right mark" to ("0x\u200E09" to listOf("0x", "U+200E", "09")),
            "right-to-left mark" to ("0x\u200F09" to listOf("0x", "U+200F", "09")),
            "right-to-left isolate" to ("0x\u206709" to listOf("0x", "U+2067", "09")),
            "first strong isolate" to ("0x\u206809" to listOf("0x", "U+2068", "09")),
            "pop directional isolate" to ("0x\u206909" to listOf("0x", "U+2069", "09")),
            "C1 next line" to ("0x\u008509" to listOf("0x", "U+0085", "09")),
            "C1 control sequence introducer" to ("0x\u009B09" to listOf("0x", "U+009B", "09")),
            "nothing but escapes" to ("\u200B\u202E" to listOf("U+200B", "U+202E")),
        )
        cases.forEach { (name, case) ->
            val (address, cells) = case
            assertEquals(name, cells, addressGroups(address))
            assertTrue(name, hasForeignCharacters(address))
            assertEquals(name, cells.map { it.startsWith("U+") }, addressCells(address).map { cell -> cell.runs.all { it.ink == e } })
        }
    }

    @Test
    fun `printable ASCII is drawn as itself and needs no warning`() {
        val printable = (0x21..0x7E).joinToString("") { it.toChar().toString() }
        assertEquals(printable, addressGroups(printable).joinToString(""))
        assertTrue(addressCells(printable).flatMap { it.runs }.none { it.ink == e })
        assertFalse(hasForeignCharacters(printable))
        vectors.forEach { (name, address) -> assertFalse(name, hasForeignCharacters(address)) }
        assertEquals("U+200B", addressEscape(0x200B))
        assertEquals("U+0020", addressEscape(0x20))
        assertEquals("U+1F600", addressEscape(0x1F600))
    }

    @Test
    fun `the mixed case of a checksum is kept group by group`() {
        assertEquals(listOf("0x", "C751", "e497", "8334", "0f2F", "5f"), addressGroups("0xC751e49783340f2F5f"))
    }

    @Test
    fun `a copy is the address as it arrived and never holds a space`() {
        vectors.forEach { (name, address) ->
            assertEquals(name, address, addressClip(address))
            assertFalse(name, ' ' in addressClip(address))
        }
    }

    @Test
    fun `a screen reader hears the groups in order with a pause between them, the 0x as an item of its own`() {
        assertEquals("0x, C331, 7430", spokenGroups("0xC3317430"))
        vectors.forEach { (name, address) ->
            assertEquals(name, address, spokenGroups(address).replace(SPOKEN_SEPARATOR, ""))
        }
    }

    @Test
    fun `four groups go on a line at the baseline phone at font scales 1_0 and 1_3`() {
        // 1080 px less two 22 dp screen paddings (58 px each), the 96 dp picture (252 px) and the 12 dp gap (32 px).
        val available = 1080 - 2 * 58 - 252 - 32
        val groupGap = 21 // 8 dp
        // Inter at 13 sp: the widest group of the vectors above is 2.84 em (Tron's), 97 px at 1.0 and 126 px at 1.3;
        // at the highlight's weight a group is a few per cent wider, still well under the 154 px a fourth cell allows.
        assertEquals(4, groupsPerLine(available, cellPx = 97, gapPx = groupGap))
        assertEquals(4, groupsPerLine(available, cellPx = 126, gapPx = groupGap))
        // "WWWW", 3.94 em, the widest a group can be: still four at 1.0, three at 1.3.
        assertEquals(4, groupsPerLine(available, cellPx = 135, gapPx = groupGap))
        assertEquals(3, groupsPerLine(available, cellPx = 175, gapPx = groupGap))
    }

    @Test
    fun `a line takes as many cells as fit, at least one and at most four`() {
        assertEquals(3, groupsPerLine(availablePx = 340, cellPx = 100, gapPx = 20))
        assertEquals(2, groupsPerLine(availablePx = 339, cellPx = 100, gapPx = 20))
        assertEquals(1, groupsPerLine(availablePx = 50, cellPx = 100, gapPx = 20))
        assertEquals(1, groupsPerLine(availablePx = -5, cellPx = 100, gapPx = 20))
        assertEquals(4, groupsPerLine(availablePx = 10_000, cellPx = 100, gapPx = 20))
        assertEquals(4, groupsPerLine(availablePx = 100, cellPx = 0, gapPx = 20))
    }

    @Test
    fun `lines keep every group in order`() {
        val groups = addressGroups(vectors.getValue("Sui, 66"))
        val lines = addressLines(groups, 4)
        assertEquals(listOf(4, 4, 4, 4, 1), lines.map { it.size })
        assertEquals(groups, lines.flatten())
        assertEquals(listOf(3, 3, 3), addressLines(addressGroups(vectors.getValue("Tron, 34")), 3).map { it.size })
    }

    @Test
    fun `cells start from the left edge, one cell and one gap apart`() {
        assertEquals(listOf(0, 120, 240, 360), (0 until 4).map { cellLeft(it, cellPx = 100, gapPx = 20) })
    }
}
