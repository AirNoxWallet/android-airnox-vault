package app.airnox.vault.text

/** A string a signing request supplied, as a signing screen shows it. Nothing in it is trusted: a printable ASCII
 * character is shown as itself, and any other one, a bidi or zero-width control included, is spelled out. */
object RequestText {

    /** U+2039 SINGLE LEFT-POINTING ANGLE QUOTATION MARK: opens an escape. */
    const val OPEN = '‹'

    /** U+203A SINGLE RIGHT-POINTING ANGLE QUOTATION MARK: closes an escape. */
    const val CLOSE = '›'

    /** Whether [codePoint] is shown as itself: printable ASCII, the space excluded. */
    fun isPlain(codePoint: Int): Boolean = codePoint in 0x21..0x7E

    /** [codePoint] as its Unicode code point, "U+200B", at least four hex digits, upper case. */
    fun escape(codePoint: Int): String = "U+" + Integer.toHexString(codePoint).uppercase().padStart(4, '0')

    /** Takes [value] as the request carried it; returns it with every character that is not [isPlain] escaped. */
    fun shown(value: String): String {
        if (value.all { isPlain(it.code) }) return value
        val out = StringBuilder(value.length + 16)
        var i = 0
        while (i < value.length) {
            val cp = value.codePointAt(i)
            if (isPlain(cp)) out.appendCodePoint(cp) else out.append(OPEN).append(escape(cp)).append(CLOSE)
            i += Character.charCount(cp)
        }
        return out.toString()
    }

    /** Takes a message's text (a signed message's body); returns it as [shown] would, except that a space between
     * two characters that draw stays a space and a line feed between two lines of text stays a line break, so the
     * words stay readable. */
    fun shownText(value: String): String = textShown(value, breaks = true)

    /** [shownText] for a text shown on one line (a memo, a comment sent to an account): every line feed is escaped
     * too, since a break inside a one-line value would hide what follows it. */
    fun shownLine(value: String): String = textShown(value, breaks = false)

    /** Takes a text the DEVICE laid out from a request's data, one fact to a line and nested facts indented;
     * returns it with each line's leading spaces and break kept, since no request value starts a line there, and
     * the rest of each line as [shownLine]. */
    fun shownLines(value: String): String = value.split('\n').joinToString("\n") { line ->
        val facts = line.trimStart(' ')
        line.substring(0, line.length - facts.length) + shownLine(facts)
    }

    private fun textShown(value: String, breaks: Boolean): String {
        if (value.all { isPlain(it.code) }) return value
        val out = StringBuilder(value.length + 16)
        var i = 0
        while (i < value.length) {
            val cp = value.codePointAt(i)
            val kept = when (cp) {
                SPACE -> standsBetween(value, i) { it != ' ' && it != '\n' }
                LINE_FEED -> breaks && standsBetween(value, i) { it != '\n' }
                else -> isPlain(cp)
            }
            if (kept) out.appendCodePoint(cp) else out.append(OPEN).append(escape(cp)).append(CLOSE)
            i += Character.charCount(cp)
        }
        return out.toString()
    }

    /** Whether the separator at [i] has a character on each side and both of them are [apart] from it. */
    private inline fun standsBetween(value: String, i: Int, apart: (Char) -> Boolean): Boolean =
        i > 0 && i < value.length - 1 && apart(value[i - 1]) && apart(value[i + 1])

    private const val SPACE = 0x20
    private const val LINE_FEED = 0x0A
}
