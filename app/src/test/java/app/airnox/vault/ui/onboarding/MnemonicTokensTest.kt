package app.airnox.vault.ui.onboarding

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Where the cursor is and what completing a word does to the text. */
class MnemonicTokensTest {

    private fun word(text: String, cursor: Int) = MnemonicTokens.wordAt(text, cursor)

    @Test
    fun `the word being typed is the one under the cursor`() {
        assertEquals("aba", word("aba", 3))
        assertEquals("aba", word("zoo aba", 7))
        // Mid-word: the WHOLE token is the candidate, because completing it replaces all of it.
        assertEquals("abandon", word("abandon zoo", 3))
    }

    @Test
    fun `a cursor after any whitespace is in no word`() {
        assertNull(MnemonicTokens.tokenAt("zoo\t", 4))
        assertNull(MnemonicTokens.tokenAt("zoo\n", 4))
        assertNull(MnemonicTokens.tokenAt("zoo\u00A0", 4))
    }

    @Test
    fun `a cursor after a space is in no word`() {
        // Suggesting for the word BEHIND the cursor here would offer to rewrite a word the user has
        // already finished and deliberately moved past.
        assertEquals("", word("zoo ", 4))
        assertNull(MnemonicTokens.tokenAt("zoo ", 4))
        assertEquals("", word("", 0))
        assertEquals("", word("   ", 2))
    }

    @Test
    fun `an out-of-range cursor is not a crash`() {
        // A stale cursor against fresh text is reachable through recomposition order, and this runs on
        // every keystroke of a recovery phrase.
        assertNull(MnemonicTokens.tokenAt("abandon", 99))
        assertNull(MnemonicTokens.tokenAt("abandon", -1))
        assertEquals("", word("abandon", 99))
    }

    @Test
    fun `completing puts one space after the word and the cursor after it`() {
        val (text, cursor) = MnemonicTokens.complete("aba", 3, "abandon")
        assertEquals("abandon ", text)
        assertEquals("the next word is typed straight away", 8, cursor)
    }

    @Test
    fun `completing does not add a second space when one follows`() {
        // "aba| zoo" -> the existing space is kept and the cursor lands after it. A phrase full of double
        // spaces still validates, but it looks broken, and here that is indistinguishable from broken.
        val (text, cursor) = MnemonicTokens.complete("aba zoo", 3, "abandon")
        assertEquals("abandon zoo", text)
        assertEquals(8, cursor)
    }

    @Test
    fun `completing replaces only the word under the cursor`() {
        val (text, cursor) = MnemonicTokens.complete("zoo aba lemon", 7, "abandon")
        assertEquals("zoo abandon lemon", text)
        assertEquals(12, cursor)
    }

    @Test
    fun `completing mid-word replaces the whole word, not the prefix`() {
        // The cursor sits after "ab" inside "abzz": the candidate is "abzz" and all of it goes.
        val (text, cursor) = MnemonicTokens.complete("abzz lemon", 2, "abandon")
        assertEquals("abandon lemon", text)
        assertEquals(8, cursor)
    }

    @Test
    fun `completing with the cursor in no word inserts at the cursor`() {
        val (text, cursor) = MnemonicTokens.complete("zoo ", 4, "abandon")
        assertEquals("zoo abandon ", text)
        assertEquals(12, cursor)
    }

    @Test
    fun `a word boundary is any whitespace, not just a space`() {
        // Not only plain spaces: a phrase pasted out of a PDF is separated by no-break spaces, and a full-width
        // keyboard's space bar produces U+3000.
        listOf('\t', '\n', '\u000B', '\u00A0', '\u3000', '\u2009').forEach { separator ->
            val text = "abandon${separator}ability"
            assertEquals("separator U+%04X".format(separator.code), listOf("abandon", "ability"), MnemonicTokens.words(text))
            assertEquals("abandon", word(text, 7))
            assertEquals("ability", word(text, 8))
            assertEquals("the whole text is two words, not one", 2, MnemonicTokens.words(text).size)
        }
    }

    @Test
    fun `the unknown words are the finished ones, and the last word is one of them`() {
        val known = { w: String -> w == "abandon" || w == "ability" }
        val text = "abandon zzz ability qqq"

        // The cursor is parked at the start: every word is finished, including the last one, the most likely place
        // for a typo. Asking whether anything follows a word would leave it unmarked while the counter counts it.
        val atStart = MnemonicTokens.unknownRanges(text, 0, known)
        assertEquals(listOf(8 until 11, 20 until 23), atStart)

        // The cursor inside a bad word suppresses only THAT word: a field that marks the word being
        // typed shouts at every first letter, which is the behaviour the marking exists to avoid.
        val inZzz = MnemonicTokens.unknownRanges(text, 9, known)
        assertEquals(listOf(20 until 23), inZzz)

        // And editing an earlier GOOD word does not un-mark the bad ones.
        val inAbandon = MnemonicTokens.unknownRanges(text, 3, known)
        assertEquals(atStart, inAbandon)
    }

    @Test
    fun `nothing is unknown in an empty or all-known phrase`() {
        val known = { w: String -> w == "abandon" }
        assertEquals(emptyList<IntRange>(), MnemonicTokens.unknownRanges("", 0, known))
        assertEquals(emptyList<IntRange>(), MnemonicTokens.unknownRanges("   ", 1, known))
        assertEquals(emptyList<IntRange>(), MnemonicTokens.unknownRanges("abandon abandon", 0, known))
    }

    @Test
    fun `the counter and the underline see the same words`() {
        // One computation for both: the counter and the underlines must not disagree about which word is not in the
        // wordlist.
        val known = { w: String -> w == "abandon" }
        val text = "abandon zzz\u00A0qqq abandon"
        val words = MnemonicTokens.words(text)
        val unknown = MnemonicTokens.unknownRanges(text, 0, known)
        assertEquals(4, words.size)
        assertEquals(2, unknown.size)
        assertEquals(
            "every unknown range must name a word the predicate rejects",
            listOf("zzz", "qqq"),
            unknown.map { text.substring(it.first, it.last + 1) },
        )
    }

    @Test
    fun `words ignores repeated and surrounding whitespace`() {
        assertEquals(listOf("a", "b", "c"), MnemonicTokens.words("  a   b \n c  "))
        assertEquals(emptyList<String>(), MnemonicTokens.words("   "))
        assertEquals(emptyList<String>(), MnemonicTokens.words(""))
    }

    @Test
    fun `a completion is always a valid edit of the text it was given`() {
        // The property that matters: whatever the cursor, the result contains the completed word and the
        // cursor is inside the new text. A violation here is a caret jumping somewhere unpredictable.
        val samples = listOf("", " ", "aba", "zoo aba", "aba zoo", "  aba  ", "one two three four")
        samples.forEach { text ->
            for (cursor in 0..text.length) {
                val (out, caret) = MnemonicTokens.complete(text, cursor, "abandon")
                // assertTrue, not kotlin.assert: assertions can be disabled by a Gradle test option,
                // and a property test that silently stops asserting is worse than no property test.
                assertTrue("lost the word in <$text> at $cursor -> <$out>", out.contains("abandon"))
                assertTrue("caret $caret outside <$out>", caret in 0..out.length)
            }
        }
    }
}
