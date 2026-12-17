package app.airnox.vault.ui.onboarding

/** Where the words are in a phrase being typed, and what completing one does to the text. */
object MnemonicTokens {

    /** The range of the word the cursor is in, or null when it is not in one. */
    fun tokenAt(text: String, cursor: Int): IntRange? {
        if (cursor < 0 || cursor > text.length) return null
        var start = cursor
        while (start > 0 && !text[start - 1].isWhitespace()) start--
        var end = cursor
        while (end < text.length && !text[end].isWhitespace()) end++
        return if (end > start) start until end else null
    }

    /** The text of the word the cursor is in, or "" when it is not in one. */
    fun wordAt(text: String, cursor: Int): String =
        tokenAt(text, cursor)?.let { text.substring(it.first, it.last + 1) } ?: ""

    /** [text] with the word at [cursor] replaced by [word], and where the cursor goes. */
    fun complete(text: String, cursor: Int, word: String): Pair<String, Int> {
        val range = tokenAt(text, cursor)
        val start = range?.first ?: cursor.coerceIn(0, text.length)
        val end = range?.let { it.last + 1 } ?: start
        val tail = text.substring(end)
        val separator = if (tail.startsWith(" ")) "" else " "
        val replaced = text.substring(0, start) + word + separator + tail
        // One space always follows the word now, whether it was inserted or already there.
        return replaced to (start + word.length + 1)
    }

    /** The words in [text], in order, ignoring any amount of surrounding or repeated whitespace. */
    fun words(text: String): List<String> = ranges(text).map { text.substring(it.first, it.last + 1) }

    /** The ranges of words not in the wordlist, excluding the one the cursor is in. The underline and the counter
     * both read it, so they cannot disagree. */
    fun unknownRanges(text: String, cursor: Int, isKnown: (String) -> Boolean): List<IntRange> {
        val inProgress = tokenAt(text, cursor)
        return ranges(text).filter { range ->
            range != inProgress && !isKnown(text.substring(range.first, range.last + 1))
        }
    }

    /** Every maximal run of non-whitespace in [text], in order. The one definition of "a word" here. */
    private fun ranges(text: String): List<IntRange> {
        val out = ArrayList<IntRange>()
        var i = 0
        while (i < text.length) {
            if (text[i].isWhitespace()) {
                i++
                continue
            }
            var end = i
            while (end < text.length && !text[end].isWhitespace()) end++
            out.add(i until end)
            i = end
        }
        return out
    }
}
