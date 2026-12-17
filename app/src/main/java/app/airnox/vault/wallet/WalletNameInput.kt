package app.airnox.vault.wallet

/** A wallet name a user TYPES holds at most [MAX_UNITS] UTF-16 units, a Kotlin String's `length` and the unit the
 * desktop's name fields count (`QLineEdit::maxLength`), so both ends count alike. The wire's own bound
 * ([WalletNames.MAX_CHARS]) is wider, so it never cuts a name a field accepted. */
object WalletNameInput {
    const val MAX_UNITS = 24

    /** [name]'s first [MAX_UNITS] units, never ending on the first half of a surrogate pair. */
    fun cut(name: String): String {
        if (name.length <= MAX_UNITS) return name
        // The last unit kept must not be the first half of a pair whose second half is cut off.
        val end = if (name[MAX_UNITS - 1].isHighSurrogate()) MAX_UNITS - 1 else MAX_UNITS
        return name.substring(0, end)
    }

    /** A field's edit from [previous] to [edited]: what the edit inserted is cut to the room left, and a surrogate
     * pair is never split. */
    fun limitEdit(previous: String, edited: String): String {
        if (edited.length <= MAX_UNITS) return edited
        var start = 0
        val shorter = minOf(previous.length, edited.length)
        while (start < shorter && previous[start] == edited[start]) start++
        if (start > 0 && previous[start - 1].isHighSurrogate()) start--
        var tail = 0
        while (tail < shorter - start &&
            previous[previous.length - 1 - tail] == edited[edited.length - 1 - tail]
        ) tail++
        if (tail > 0 && previous[previous.length - tail].isLowSurrogate()) tail--
        val kept = previous.substring(0, start) + previous.substring(previous.length - tail)
        val inserted = edited.substring(start, edited.length - tail)
        var room = (MAX_UNITS - kept.length).coerceIn(0, inserted.length)
        if (room > 0 && inserted[room - 1].isHighSurrogate()) room--
        // A name already past the limit (saved before it) is cut as well: the field never shows more than 24.
        return cut(previous.substring(0, start) + inserted.substring(0, room) + previous.substring(previous.length - tail))
    }
}
