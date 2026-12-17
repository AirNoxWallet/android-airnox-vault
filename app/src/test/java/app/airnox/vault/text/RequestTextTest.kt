package app.airnox.vault.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The one escaping path for strings a signing request supplied: each class of character a hostile desktop could
 * use to hide or reorder text on the confirm screen comes out visible, and printable ASCII comes out untouched. */
class RequestTextTest {

    private fun escaped(cp: Int) = "${RequestText.OPEN}${RequestText.escape(cp)}${RequestText.CLOSE}"

    @Test
    fun `printable ascii is shown as it arrived`() {
        val all = (0x21..0x7E).joinToString("") { it.toChar().toString() }
        assertEquals(all, RequestText.shown(all))
        assertEquals("type.googleapis.com/protocol.TransferContract", RequestText.shown("type.googleapis.com/protocol.TransferContract"))
        assertEquals("", RequestText.shown(""))
    }

    @Test
    fun `the edges of the plain range are exact`() {
        assertTrue(RequestText.isPlain(0x21))
        assertTrue(RequestText.isPlain(0x7E))
        assertFalse(RequestText.isPlain(0x20))
        assertFalse(RequestText.isPlain(0x7F))
        assertEquals("a${escaped(0x20)}b", RequestText.shown("a b"))
        assertEquals("a${escaped(0x7F)}", RequestText.shown("a\u007F"))
    }

    @Test
    fun `a bidi control is escaped, never drawn`() {
        for (cp in listOf(0x202A, 0x202B, 0x202C, 0x202D, 0x202E, 0x2066, 0x2067, 0x2068, 0x2069, 0x200E, 0x200F, 0x061C)) {
            assertEquals("x${escaped(cp)}y", RequestText.shown("x${String(Character.toChars(cp))}y"))
        }
        assertEquals("type${escaped(0x202E)}lru", RequestText.shown("type‮lru"))
    }

    @Test
    fun `a zero-width character is escaped`() {
        for (cp in listOf(0x200B, 0x200C, 0x200D, 0x2060, 0xFEFF, 0x00AD)) {
            assertEquals("a${escaped(cp)}", RequestText.shown("a${cp.toChar()}"))
        }
    }

    @Test
    fun `a combining mark and a non-ascii letter are escaped`() {
        assertEquals("e${escaped(0x0301)}", RequestText.shown("é"))
        // A Cyrillic "a" looks like the Latin one: shown as itself it would pass for it.
        assertEquals("p${escaped(0x0430)}y", RequestText.shown("pаy"))
    }

    @Test
    fun `c0 and c1 controls are escaped`() {
        assertEquals("${escaped(0x00)}${escaped(0x0A)}${escaped(0x1B)}", RequestText.shown("\u0000\n\u001B"))
        assertEquals("${escaped(0x85)}${escaped(0x9B)}", RequestText.shown("\u0085\u009B"))
    }

    @Test
    fun `a surrogate pair is one character and a lone surrogate its own`() {
        assertEquals("a${escaped(0x1F600)}b", RequestText.shown("a😀b"))
        assertEquals(escaped(0x10FFFF), RequestText.shown(String(Character.toChars(0x10FFFF))))
        assertEquals("a${escaped(0xD83D)}b", RequestText.shown("a\uD83Db"))
        assertEquals("${escaped(0xDE00)}${escaped(0xD83D)}", RequestText.shown("\uDE00\uD83D"))
    }

    @Test
    fun `the brackets cannot be forged by the request`() {
        val forged = "${RequestText.OPEN}U+202E${RequestText.CLOSE}"
        assertEquals("${escaped(0x2039)}U+202E${escaped(0x203A)}", RequestText.shown(forged))
    }

    @Test
    fun `the escape spells the code point in at least four upper-case hex digits`() {
        assertEquals("U+0007", RequestText.escape(0x07))
        assertEquals("U+202E", RequestText.escape(0x202E))
        assertEquals("U+1F600", RequestText.escape(0x1F600))
    }

    @Test
    fun `a message keeps its spaces and line breaks and escapes everything else`() {
        assertEquals("Sign in to example.com\nNonce: 7", RequestText.shownText("Sign in to example.com\nNonce: 7"))
        assertEquals("", RequestText.shownText(""))
        // A deposit memo spelled in MATHEMATICAL BOLD DIGITs reads as the real figure unless each digit is escaped.
        val bold = (0..3).joinToString("") { String(Character.toChars(0x1D7CE + it)) }
        assertEquals((0x1D7CE..0x1D7D1).joinToString("") { escaped(it) }, RequestText.shownText(bold))
        // A variation selector after a digit draws nothing.
        assertEquals("4${escaped(0xFE0F)}8", RequestText.shownText("4\uFE0F8"))
        // A non-ASCII space is not the space it looks like.
        assertEquals("to${escaped(0x2002)}app ${escaped(0x00A0)}x", RequestText.shownText("to\u2002app \u00A0x"))
        // A Cyrillic letter in a domain, a carriage return and a tab are escaped like any other.
        assertEquals("app.uniswap.${escaped(0x043E)}rg${escaped(0x0D)}${escaped(0x09)}", RequestText.shownText("app.uniswap.\u043Erg\r\t"))
        assertEquals("a${escaped(0x202E)}b\nc", RequestText.shownText("a\u202Eb\nc"))
    }

    // Two memos that differ only in a space or a line feed must not read alike: `4815162342 ` is not `4815162342`.
    private val sp = escaped(0x20)
    private val lf = escaped(0x0A)

    @Test
    fun `a space at an edge of a line or beside another is escaped`() {
        assertEquals("4815162342$sp", RequestText.shownText("4815162342 "))
        assertEquals("${sp}4815162342", RequestText.shownText(" 4815162342"))
        assertEquals("4815$sp${sp}162342", RequestText.shownText("4815  162342"))
        assertEquals("a$sp\nb", RequestText.shownText("a \nb"))
        assertEquals("a\n${sp}b", RequestText.shownText("a\n b"))
        assertEquals(sp, RequestText.shownText(" "))
        assertEquals("a b c", RequestText.shownText("a b c"))
    }

    @Test
    fun `a line feed is a break only between two lines of text`() {
        assertEquals("4815162342$lf", RequestText.shownText("4815162342\n"))
        assertEquals("${lf}4815162342", RequestText.shownText("\n4815162342"))
        assertEquals("a$lf${lf}b", RequestText.shownText("a\n\nb"))
        assertEquals("a\nb\nc", RequestText.shownText("a\nb\nc"))
        assertEquals("a${escaped(0x0D)}\nb", RequestText.shownText("a\r\nb"))
        assertEquals(lf, RequestText.shownText("\n"))
    }

    @Test
    fun `a one-line text escapes every line feed and keeps the space rule`() {
        assertEquals("4815162342${lf}x", RequestText.shownLine("4815162342\nx"))
        assertEquals("Order 7731", RequestText.shownLine("Order 7731"))
        assertEquals("Order$sp${sp}7731$sp", RequestText.shownLine("Order  7731 "))
        assertEquals("4815${escaped(0xFE0F)}162342", RequestText.shownLine("4815\uFE0F162342"))
        assertEquals("", RequestText.shownLine(""))
    }

    @Test
    fun `a text the device laid out keeps its lines and their indent, and nothing a value adds`() {
        assertEquals("details:\n  token: 0xab\n    deep: 1", RequestText.shownLines("details:\n  token: 0xab\n    deep: 1"))
        assertEquals("  name: \"A$sp${sp}B${escaped(0x202E)}\"", RequestText.shownLines("  name: \"A  B\u202E\""))
        assertEquals("a$sp\nb", RequestText.shownLines("a \nb"))
        assertEquals("", RequestText.shownLines(""))
    }
}
