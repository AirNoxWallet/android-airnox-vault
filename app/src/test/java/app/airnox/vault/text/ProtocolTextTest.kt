package app.airnox.vault.text

import java.io.File
import java.text.Bidi
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.w3c.dom.Element

/** Protocol values read the same in every language: ASCII digits, inside a left-to-right isolate. Run under
 * locales whose digits are not ASCII and against the real templates in `strings.xml`. */
class ProtocolTextTest {

    private lateinit var saved: Locale

    @Before fun keep() {
        saved = Locale.getDefault()
    }

    @After fun restore() = Locale.setDefault(saved)

    private val locales = listOf("ar", "ar-EG", "fa", "hi-IN-u-nu-deva", "en").map(Locale::forLanguageTag)

    private fun nonAsciiDigits(s: String) = s.filter { Character.isDigit(it) && it !in '0'..'9' }

    private fun isolated(s: String) = "${ProtocolText.LRI}$s${ProtocolText.PDI}"

    @Test
    fun `the fixture locales really write other digits, so a pass below means something`() {
        for (tag in listOf("ar-EG", "fa", "hi-IN-u-nu-deva")) {
            val l = Locale.forLanguageTag(tag)
            assertNotEquals("$tag must not format %d in ASCII", "1234", String.format(l, "%d", 1234))
            Locale.setDefault(l)
            assertNotEquals("$tag as the default must not either", "1234", String.format("%d", 1234))
        }
    }

    @Test
    fun `a number is ASCII digits and isolated under every default locale`() {
        for (l in locales) {
            Locale.setDefault(l)
            assertEquals(l.toLanguageTag(), isolated("1234567"), ProtocolText.of(1_234_567L))
            assertEquals(l.toLanguageTag(), isolated("42"), ProtocolText.of(42))
            assertEquals(l.toLanguageTag(), isolated("-1"), ProtocolText.of(-1))
        }
    }

    @Test
    fun `a spelled value is isolated as it came, and an empty one stays empty`() {
        assertEquals(isolated("m/44'/60'/0'"), ProtocolText.of("m/44'/60'/0'"))
        assertEquals(isolated("0.000000001"), ProtocolText.of("0.000000001"))
        assertEquals("", ProtocolText.of(""))
        assertEquals('⁦', ProtocolText.LRI)
        assertEquals('⁩', ProtocolText.PDI)
    }

    @Test
    fun `a caption is isolated with its own first strong direction, and an empty one stays empty`() {
        assertEquals("${ProtocolText.FSI}#${isolated("3")}${ProtocolText.PDI}", ProtocolText.caption("#${ProtocolText.of(3)}"))
        assertEquals("", ProtocolText.caption(""))
        assertEquals('⁨', ProtocolText.FSI)
    }

    /** [text] in the order it is drawn, left to right, in a paragraph of direction [rtl]; the isolates dropped. */
    private fun drawn(text: String, rtl: Boolean): String {
        val bidi = Bidi(text, if (rtl) Bidi.DIRECTION_RIGHT_TO_LEFT else Bidi.DIRECTION_LEFT_TO_RIGHT)
        val levels = ByteArray(text.length) { bidi.getLevelAt(it).toByte() }
        val chars: Array<Any> = text.map { it as Any }.toTypedArray()
        Bidi.reorderVisually(levels, 0, chars, 0, chars.size)
        return chars.joinToString("").filter { it != ProtocolText.LRI && it != ProtocolText.FSI && it != ProtocolText.PDI }
    }

    @Test
    fun `the index caption keeps its sign before its number in a right-to-left line`() {
        val template = sourceStrings().getValue("address_coordinate_index")
        val bare = String.format(Locale.ROOT, template, ProtocolText.of(3))
        assertEquals("the bare caption is turned round, so the case below means something", "3#", drawn(bare, rtl = true))
        assertEquals("#3", drawn(ProtocolText.caption(bare), rtl = true))
        assertEquals("#3", drawn(ProtocolText.caption(bare), rtl = false))
    }

    @Test
    fun `the detail's branch and index read in a right-to-left sentence with the index caption whole`() {
        val strings = sourceStrings()
        val caption = ProtocolText.caption(String.format(Locale.ROOT, strings.getValue("address_coordinate_index"), ProtocolText.of(13)))
        // A right-to-left branch word, as an Arabic translation will place it.
        val shown = String.format(Locale.ROOT, strings.getValue("address_detail_branch_index"), "استلام", caption)
        assertTrue(drawn(shown, rtl = true), drawn(shown, rtl = true).startsWith("#13 "))
        assertFalse("the sign is the caption's, not the sentence's: $shown", shown.replace(caption, "").contains('#'))
    }

    @Test
    fun `no translatable string carries a path's separators beside a placeholder`() {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(repoFile("app/src/main/res/values/strings.xml"))
        val nodes = doc.getElementsByTagName("string")
        val beside = Regex("%\\d+\\\$s['/]|/%\\d+\\\$s")
        val offenders = (0 until nodes.length).map { nodes.item(it) as Element }
            .filter { it.getAttribute("translatable") != "false" }
            .filter { beside.containsMatchIn(it.textContent.replace("\\'", "'")) }
            .map { it.getAttribute("name") }
        assertEquals("a path is one placeholder, placed whole by ProtocolText", emptyList<String>(), offenders)
    }

    // Each key that places a protocol value, with what goes in each of its slots: P(...) a protocol value,
    // a bare String a word. Every protocol slot must be `%s`: a `%d` would localise the digits.
    private class P(val v: Any)

    private val protocolKeys: Map<String, List<Any>> = mapOf(
        "wallets_meta_value" to listOf(P(3L), P(7L)),
        "wallets_meta_value_unsynced" to listOf(P(0L), P(0L)),
        "wallets_row_identity" to listOf(P("1a2b3c4d"), "bip39"),
        "address_coordinate_index" to listOf(P(3)),
        "address_coordinate_account" to listOf(P(3)),
        "address_branch_caption" to listOf("RECEIVING", P("m/44'/60'/0'/0")),
        "address_detail_branch_index" to listOf("Receiving", P(13)),
        "address_chain_caption_accounts" to listOf("Solana", P("m/44'/501'")),
        "address_chain_caption_account_level" to listOf("Ethereum", P("m/44'/60'/0'")),
        "address_master_key_identity" to listOf(P("1a2b3c4d"), P("aaaaaaaaaaaaaaaa")),
        "pairing_identity" to listOf(P("0123456789…9876543210")),
        "pairing_fingerprint" to listOf(P("0123456789…9876543210")),
        "session_path_value" to listOf(P("m/44'/60'/0'/0/15"), "bip44"),
        "session_decision_sent" to listOf(P("0x" + "ab".repeat(32))),
        "signing_amount_wei" to listOf(P("0.5"), P("500000000000000000")),
        "signing_amount_lamports" to listOf(P("0.5"), P("500000000")),
        "signing_amount_mist" to listOf(P("0.5"), P("500000000")),
        "signing_amount_sun" to listOf(P("0.5"), P("500000")),
        "signing_amount_nanotons" to listOf(P("0.5"), P("500000000")),
        "signing_amount_sat" to listOf(P("0.005"), P("500000")),
        "signing_amount_token_scaled" to listOf(P("10"), P("10000000")),
        "signing_amount_token_unscaled" to listOf(P("250000")),
        "amount_named" to listOf(P("12.5"), P("USDC")),
        "amount_raw_wei" to listOf(P("500000000000000000")),
        "amount_raw_lamports" to listOf(P("500000000")),
        "amount_raw_mist" to listOf(P("500000000")),
        "amount_raw_sun" to listOf(P("500000")),
        "amount_raw_nanotons" to listOf(P("500000000")),
        "amount_raw_sat" to listOf(P("500000")),
        "amount_raw_units" to listOf(P("12500000")),
    )

    private fun repoFile(path: String): File =
        listOf(File("../$path"), File(path)).firstOrNull { it.isFile }
            ?: error("not found from ${File(".").absolutePath}: $path")

    /** The source strings as `Resources` would hand them to the formatter: tags dropped, `\'` unescaped. */
    private fun sourceStrings(): Map<String, String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(repoFile("app/src/main/res/values/strings.xml"))
        val nodes = doc.getElementsByTagName("string")
        return (0 until nodes.length).associate { i ->
            val e = nodes.item(i) as Element
            e.getAttribute("name") to e.textContent.replace("\\'", "'").replace("\\\"", "\"")
        }
    }

    @Test
    fun `every protocol slot in the source strings is a percent-s, never a percent-d`() {
        val strings = sourceStrings()
        for ((key, slots) in protocolKeys) {
            val template = strings[key] ?: error("$key is not in strings.xml")
            slots.forEachIndexed { i, slot ->
                if (slot is P) {
                    assertTrue("$key slot ${i + 1} must be %${i + 1}\$s: $template", template.contains("%${i + 1}\$s"))
                }
            }
            assertFalse("$key places a number with %d: $template", Regex("%\\d+\\\$d").containsMatchIn(template))
        }
    }

    @Test
    fun `the real templates keep protocol values ASCII and isolated under ar, fa and hi`() {
        val strings = sourceStrings()
        for (l in locales) {
            Locale.setDefault(l)
            for ((key, slots) in protocolKeys) {
                val args = slots.map { slot ->
                    if (slot !is P) slot
                    else when (val v = slot.v) {
                        is Long -> ProtocolText.of(v)
                        is Int -> ProtocolText.of(v)
                        else -> ProtocolText.of(v as String)
                    }
                }.toTypedArray()
                val shown = String.format(l, strings.getValue(key), *args)
                val tag = "${l.toLanguageTag()} $key: $shown"
                assertEquals(tag, "", nonAsciiDigits(shown))
                for (slot in slots) {
                    if (slot is P) assertTrue(tag, shown.contains(isolated(slot.v.toString())))
                }
            }
        }
    }
}
