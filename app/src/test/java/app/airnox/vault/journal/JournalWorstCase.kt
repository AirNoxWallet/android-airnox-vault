package app.airnox.vault.journal

/** Records at the journal's bounds: every field its scope allows, every text at its bound, every item. */
object JournalWorstCase {
    /** U+4E2D: one UTF-16 unit, three bytes of UTF-8. */
    const val WIDE = '中'

    /** A [kind] / [outcome] record built by [JournalRecord.of] with every entry field and
     * [JournalRecord.MAX_ITEMS] items of every item field: each text is [fill] repeated to its bound, those in
     * [ascii] are ASCII digits at their bound instead. */
    fun record(
        kind: JournalKind = JournalKind.TX_SIGN,
        outcome: JournalOutcome = kind.outcomes.first(),
        fill: Char = WIDE,
        ascii: Set<JournalField> = emptySet(),
    ): JournalRecord {
        val (entryTexts, entryNumbers) = fields(item = false, fill, ascii)
        val (itemTexts, itemNumbers) = fields(item = true, fill, ascii)
        val items = List(JournalRecord.MAX_ITEMS) { JournalItem(itemTexts, itemNumbers) }
        return JournalRecord.of(1_700_000_000_123L, kind, outcome, entryTexts, entryNumbers, items)
    }

    /** The texts and numbers of every field allowed on an entry ([item] false) or in an item. */
    fun fields(
        item: Boolean,
        fill: Char = WIDE,
        ascii: Set<JournalField> = emptySet(),
    ): Pair<Map<JournalField, String>, Map<JournalField, Long>> {
        val allowed = JournalField.entries.filter { it.allowedIn(item) }
        val texts = allowed.filter { it.text }
            .associateWith { f -> (if (f in ascii) '7' else fill).toString().repeat(f.bound) }
        val numbers = allowed.filter { !it.text }.associateWith { Long.MAX_VALUE - it.code }
        return texts to numbers
    }

    fun utf8(value: String): Int = value.toByteArray(Charsets.UTF_8).size

    /** Every text of [record], the entry's and its items', with its field. */
    fun texts(record: JournalRecord): List<Pair<JournalField, String>> =
        record.texts.toList() + record.items.flatMap { it.texts.toList() }
}
