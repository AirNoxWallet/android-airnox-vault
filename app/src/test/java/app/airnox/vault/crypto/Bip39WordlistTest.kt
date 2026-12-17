package app.airnox.vault.crypto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The suggestion lookup, on a small list so the expected answers can be read off by eye. */
class Bip39WordlistTest {

    // Sorted, as the class requires. Chosen so prefixes overlap: ab* has four, abandon is also a prefix
    // of abandoned, and zoo sits alone at the end.
    private val list = Bip39Wordlist(
        listOf("abandon", "abandoned", "ability", "able", "about", "zebra", "zoo"),
    )

    @Test
    fun `a prefix opens its block, in list order`() {
        assertEquals(listOf("abandon", "abandoned", "ability", "able", "about"), list.suggest("ab"))
        assertEquals(listOf("abandon", "abandoned"), list.suggest("aban"))
        assertEquals(listOf("abandoned"), list.suggest("abandone"))
    }

    @Test
    fun `a word that is also a prefix suggests itself first`() {
        // "abandon" is a member AND the start of "abandoned": both must be offered, in order, or a user
        // typing the shorter word is shown only the longer one.
        assertEquals(listOf("abandon", "abandoned"), list.suggest("abandon"))
    }

    @Test
    fun `the limit is honoured and never exceeded`() {
        assertEquals(listOf("abandon", "abandoned"), list.suggest("ab", limit = 2))
        assertEquals(emptyList<String>(), list.suggest("ab", limit = 0))
        assertEquals(emptyList<String>(), list.suggest("ab", limit = -1))
    }

    @Test
    fun `an empty prefix suggests nothing`() {
        // Six arbitrary words beside an empty field is noise: the user has not narrowed anything yet.
        assertEquals(emptyList<String>(), list.suggest(""))
        assertEquals(emptyList<String>(), list.suggest("   "))
    }

    @Test
    fun `a prefix nobody starts with suggests nothing`() {
        assertEquals(emptyList<String>(), list.suggest("qq"))
        // Past the end of the list — the insertion point is size, which must not be dereferenced.
        assertEquals(emptyList<String>(), list.suggest("zzzz"))
        // Before the first word.
        assertEquals(emptyList<String>(), list.suggest("aa"))
    }

    @Test
    fun `the last word is reachable`() {
        // An off-by-one at the upper bound is the classic binary-search bug and it hides at the edge.
        assertEquals(listOf("zoo"), list.suggest("zo"))
        assertTrue(list.contains("zoo"))
    }

    @Test
    fun `membership is case and whitespace insensitive`() {
        // The keyboard capitalises and pads; the wordlist does neither. A phrase pasted with a trailing
        // space must not read as a non-member word.
        assertTrue(list.contains("abandon"))
        assertTrue(list.contains("ABANDON"))
        assertTrue(list.contains("  Abandon "))
        assertFalse(list.contains("abandonn"))
        assertFalse(list.contains(""))
    }

    @Test
    fun `suggestions are case insensitive too`() {
        assertEquals(listOf("abandon", "abandoned"), list.suggest("ABAN"))
    }

    @Test
    fun `an unsorted or duplicated list is refused at construction`() {
        // Every lookup depends on the order. A list that arrives wrong must fail HERE, where the stack
        // trace names the cause, rather than quietly returning wrong suggestions at the point of use.
        val unsorted = runCatching { Bip39Wordlist(listOf("zoo", "abandon")) }
        assertTrue("an unsorted list must be refused", unsorted.isFailure)
        val duplicated = runCatching { Bip39Wordlist(listOf("abandon", "abandon")) }
        assertTrue("a duplicated list must be refused", duplicated.isFailure)
        val empty = runCatching { Bip39Wordlist(emptyList()) }
        assertTrue("an empty list must be refused", empty.isFailure)
    }
}
