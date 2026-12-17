package app.airnox.vault.text

/** A protocol value placed into a sentence, isolated and left to right. Its string resources place it as `%s`,
 * never `%d`, which would write the locale's own digits. */
object ProtocolText {

    /** U+2066 LEFT-TO-RIGHT ISOLATE: opens the value's own left-to-right run. */
    const val LRI = '⁦'

    /** U+2068 FIRST STRONG ISOLATE: opens a run whose direction is its own first letter's, left to right without one. */
    const val FSI = '⁨'

    /** U+2069 POP DIRECTIONAL ISOLATE: closes either. */
    const val PDI = '⁩'

    /** Takes a value that is already its protocol spelling (a path, an address, a `toPlainString()` amount) and
     * returns it isolated. */
    fun of(value: String): String = if (value.isEmpty()) value else "$LRI$value$PDI"

    /** A number in ASCII digits regardless of the default locale, isolated. */
    fun of(value: Long): String = of(value.toString())

    /** As [of] for a [Long]. */
    fun of(value: Int): String = of(value.toLong())

    /** Takes a short caption that a sentence or a row places as one unit and that holds a value from [of] beside a
     * sign or a word ("#3", "account 3"), and returns it isolated with its own direction: left to right when it
     * has no letter, so a right-to-left line keeps the sign before the number; right to left when its words are. */
    fun caption(text: String): String = if (text.isEmpty()) text else "$FSI$text$PDI"
}
