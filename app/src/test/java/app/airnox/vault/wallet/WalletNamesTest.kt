package app.airnox.vault.wallet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The rule a wallet's name is cleaned by before it is sent, on the desktop's test vectors. A lone surrogate
 * stands for the invalid UTF-8 a String cannot hold. */
class WalletNamesTest {

    private fun repeat(unit: String, n: Int): String = unit.repeat(n)

    @Test
    fun `the cap is 64 code points`() {
        assertEquals(64, WalletNames.MAX_CHARS)
    }

    @Test
    fun `ordinary names pass unchanged in any script`() {
        assertEquals("Cold storage", WalletNames.clean("Cold storage"))
        assertEquals("Холодный кошелёк", WalletNames.clean("Холодный кошелёк"))
    }

    @Test
    fun `a whitespace control becomes one space and spaces are trimmed`() {
        assertEquals("Cold storage", WalletNames.clean("Cold\nstorage"))
        assertEquals("Cold storage", WalletNames.clean("\tCold storage \r\n"))
        assertEquals("", WalletNames.clean("\u0085 "))
    }

    @Test
    fun `other controls and the bidi formatting characters are dropped`() {
        assertEquals("Coldstorage", WalletNames.clean("Cold\u0000stor\u0007age"))
        assertEquals("gnp.exe", WalletNames.clean("‮gnp.exe"))
        assertEquals("abcd", WalletNames.clean("a⁦b⁩c‏d"))
    }

    @Test
    fun `a name with spaces and letters in any script reads as typed`() {
        assertEquals("Main wallet", WalletNames.clean("Main wallet"))
        assertEquals("Основной кошелёк", WalletNames.clean("Основной кошелёк"))
        assertEquals("Café ☕ 2", WalletNames.clean("Café ☕ 2"))
    }

    @Test
    fun `every character that draws nothing is dropped`() {
        assertEquals("Main", WalletNames.clean("Ma\u200Bin")) // a zero-width space
        assertEquals("Main", WalletNames.clean("\u202EMain")) // a right-to-left override
        assertEquals("Main", WalletNames.clean("Ma\u2066in\u2069")) // an isolate and its end
        assertEquals("Main", WalletNames.clean("\uFEFFMa\u00ADi\u200Dn\u2060")) // BOM, soft hyphen, joiner, word joiner
    }

    @Test
    fun `the characters outside Cc and Cf that draw nothing are dropped too`() {
        fun cp(code: Int) = String(Character.toChars(code))
        assertEquals("Main", WalletNames.clean("Main\u034F")) // the combining grapheme joiner
        assertEquals("Main", WalletNames.clean("M\u180Bai\u180Dn")) // the Mongolian variation selectors
        assertEquals("Main", WalletNames.clean("Ma\u180Fin")) // the fourth Mongolian variation selector
        assertEquals("Main", WalletNames.clean("\u17B4Ma\u17B5in")) // the Khmer inherent vowels
        assertEquals("Main", WalletNames.clean("Ma\uFE00in\uFE0F")) // the variation selectors 1 and 16
        assertEquals("Main", WalletNames.clean("Ma" + cp(0xE0100) + "in" + cp(0xE01EF))) // the supplementary ones
        assertEquals("Main", WalletNames.clean("\u115FMa\u1160in")) // the Hangul choseong and jungseong fillers
        assertEquals("Main", WalletNames.clean("Ma\u3164in\uFFA0")) // the Hangul filler and its halfwidth form
        assertEquals("Main", WalletNames.clean("\u2800Main")) // the blank Braille pattern
        // Their neighbours draw something and stay.
        assertEquals("a\uFE10\u2801\u180A\u1810\u17B3\u17B6", WalletNames.clean("a\uFE10\u2801\u180A\u1810\u17B3\u17B6"))
        assertTrue(WalletNames.isTaken("Main\u034F", listOf("Main")))
        assertEquals("", WalletNames.clean("\u3164 \u2800"))
    }

    @Test
    fun `a run of white space of any kind becomes one space`() {
        assertEquals("Main wallet", WalletNames.clean("Main  \t wallet"))
        assertEquals("Main wallet", WalletNames.clean("Main\u00A0\u3000wallet")) // no-break and ideographic spaces
        assertEquals("Main wallet", WalletNames.clean("Main \u200B wallet")) // the spaces around a dropped one meet
        assertEquals("Main wallet", WalletNames.clean("Main\u2028wallet"))
        assertEquals("Main wallet", WalletNames.clean("Main\u0085wallet"))
    }

    @Test
    fun `the cap counts code points and cuts at one`() {
        assertEquals(repeat("я", 64), WalletNames.clean(repeat("я", 70)))
        val grin = String(Character.toChars(0x1F600))
        assertEquals(repeat("a", 63) + grin, WalletNames.clean(repeat("a", 63) + grin + "b"))
        assertEquals(repeat("b", 64), WalletNames.clean(repeat("‎", 10) + repeat("b", 64)))
    }

    @Test
    fun `a lone surrogate is dropped`() {
        assertEquals("AB", WalletNames.clean("A\uD800B"))
        assertEquals("AB", WalletNames.clean("A\uDC00B"))
    }

    @Test
    fun `a name is taken when another reads the same once cleaned, in any case`() {
        assertTrue(WalletNames.isTaken("Main", listOf("Cold", "Main")))
        assertTrue(WalletNames.isTaken("  mAIN ", listOf("Main")))
        assertTrue(WalletNames.isTaken("Ma\u200Ein", listOf("MAIN\t"))) // a bidi mark and a tab are not shown
        assertFalse(WalletNames.isTaken("Main 2", listOf("Main")))
        assertFalse(WalletNames.isTaken("Main", emptyList()))
        assertFalse(WalletNames.isTaken("\u200E", listOf(""))) // nothing shown is no name, so none to take
    }
}
