package app.airnox.vault.crypto

/** The BIP-39 English wordlist, for suggesting words as they are typed. A phrase with one wrong letter fails its
 * checksum, and the user can only be told the whole phrase is invalid (naming the word would tell anyone holding
 * the phone), so offering the real words prevents the mistake instead of diagnosing it. */
class Bip39Wordlist(private val words: List<String>) {
    init {
        require(words.isNotEmpty()) { "an empty wordlist can suggest nothing" }
        // Sorted is not a nicety, it is the precondition every lookup here depends on. Checked once, at
        // construction, so a list that arrives out of order fails here rather than silently returning
        // wrong answers at the point of use.
        require(words.asSequence().zipWithNext().all { (a, b) -> a < b }) {
            "the wordlist must be sorted and free of duplicates"
        }
    }

    val size: Int get() = words.size

    /** Whether [word] is a member. Case-insensitive, because the keyboard capitalises and the list does not. */
    fun contains(word: String): Boolean = words.binarySearch(word.trim().lowercase()) >= 0

    /** Up to [limit] words starting with [prefix], in list order. */
    fun suggest(prefix: String, limit: Int = DEFAULT_SUGGESTIONS): List<String> {
        val needle = prefix.trim().lowercase()
        if (needle.isEmpty() || limit <= 0) return emptyList()
        // binarySearch returns the insertion point (negated, minus one) when absent: either way that is
        // the index of the first word not less than the prefix, which is where its block begins.
        val found = words.binarySearch(needle)
        val from = if (found >= 0) found else -(found + 1)
        val out = ArrayList<String>(limit)
        var i = from
        while (i < words.size && out.size < limit && words[i].startsWith(needle)) {
            out.add(words[i])
            i++
        }
        return out
    }

    companion object {
        /** Six fits a phone's width as chips without wrapping into a wall of words. */
        const val DEFAULT_SUGGESTIONS = 6

        /** The core's own list, loaded once. */
        val native: Bip39Wordlist by lazy { Bip39Wordlist(SeedGenerator.wordlist()) }
    }
}
