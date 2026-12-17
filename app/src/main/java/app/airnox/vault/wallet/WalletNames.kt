package app.airnox.vault.wallet

/** A wallet's name as this phone shows it on a signing screen and sends it to a paired desktop (WALLET_LIST),
 * cleaned. */
object WalletNames {

    const val MAX_CHARS = 64

    fun clean(name: String): String {
        val kept = ArrayList<Int>(name.length)
        var i = 0
        while (i < name.length) {
            val cp = name.codePointAt(i)
            i += Character.charCount(cp)
            when {
                cp in 0xD800..0xDFFF -> Unit
                isWhiteSpace(cp) -> if (kept.lastOrNull() != ' '.code) kept.add(' '.code)
                isDropped(cp) -> Unit
                else -> kept.add(cp)
            }
        }
        var first = 0
        var last = kept.size
        while (first < last && kept[first] == ' '.code) first++
        while (last > first && kept[last - 1] == ' '.code) last--
        if (last - first > MAX_CHARS) last = first + MAX_CHARS
        val out = StringBuilder(last - first)
        for (k in first until last) out.appendCodePoint(kept[k])
        return out.toString()
    }

    /** Whether [name] reads as one of [others] does, as a wallet's name is shown: both cleaned (trimmed with
     * them), compared in any case. A name that cleans to nothing is never taken; a blank name is refused on its
     * own. */
    fun isTaken(name: String, others: Iterable<String>): Boolean {
        val shown = clean(name)
        return shown.isNotEmpty() && others.any { clean(it).equals(shown, ignoreCase = true) }
    }

    private fun isWhiteSpace(cp: Int): Boolean =
        cp in 0x09..0x0D || cp == 0x85 || cp == 0x2028 || cp == 0x2029 ||
            Character.getType(cp) == Character.SPACE_SEPARATOR.toInt()

    private fun isDropped(cp: Int): Boolean =
        Character.getType(cp).let { it == Character.CONTROL.toInt() || it == Character.FORMAT.toInt() } ||
            drawsNothing(cp)

    // Outside Cc and Cf, yet drawn as nothing: the combining grapheme joiner, the variation selectors (the four
    // Mongolian ones included), the Khmer inherent vowels, the Hangul fillers and the blank Braille pattern.
    private fun drawsNothing(cp: Int): Boolean =
        cp == 0x034F || cp in 0x180B..0x180D || cp == 0x180F || cp in 0xFE00..0xFE0F || cp in 0xE0100..0xE01EF ||
            cp == 0x17B4 || cp == 0x17B5 || cp == 0x115F || cp == 0x1160 || cp == 0x3164 || cp == 0xFFA0 || cp == 0x2800
}
