package app.airnox.vault.journal

/** The journal's vocabulary: the kinds of action, how each can end, and which fields an entry may keep. Values are
 * only [String] and [Long]: no type here can carry a key, a seed or a password. */
enum class JournalOutcome(val code: Int) {
    APPROVED(1), SIGNED(2), SIGN_FAILED(3), LATE(4), DEVICE_FAULT(5), DECLINED(6), DECLINED_BY_RULE(7),
    TIMED_OUT(8), HELD_EXPIRED(9), WITHDRAWN(10), LINK_CLOSED(11), ABANDONED(12), APP_LOCKED(13),
    JOURNAL_REFUSED(14), REPORTED(15), PAIRED(16), SAS_REFUSED(17), REFUSED_BY_PHONE(18), FORGOTTEN(19),
    UNPAIRED_BY_DESKTOP(20), SHARED(21), WITHDRAWN_BY_PERSON(22), WITHDRAWN_BY_DESKTOP(23), CREATED(24),
    IMPORTED(25), RENAMED(26), DELETED(27), CONFIRMED(28), CANCELLED(29), LOCKED_OUT(30), RESET(31), LOST(32),
    DONE(33), MARKED_COLD(34), MARKED_HOT(35),
    ;

    companion object {
        private val byCode = entries.associateBy { it.code }

        /** The outcome written as [code], or null for a code this build does not know. */
        fun of(code: Int): JournalOutcome? = byCode[code]
    }
}

private val SIGNING_OUTCOMES = setOf(
    JournalOutcome.APPROVED, JournalOutcome.SIGNED, JournalOutcome.SIGN_FAILED, JournalOutcome.LATE,
    JournalOutcome.DEVICE_FAULT, JournalOutcome.DECLINED, JournalOutcome.DECLINED_BY_RULE, JournalOutcome.TIMED_OUT,
    JournalOutcome.HELD_EXPIRED, JournalOutcome.WITHDRAWN, JournalOutcome.LINK_CLOSED, JournalOutcome.ABANDONED,
    JournalOutcome.APP_LOCKED, JournalOutcome.JOURNAL_REFUSED,
)

/** What a signing entry reads as under the "Important" filter; the rest of [SIGNING_OUTCOMES] shows under "All". */
private val SIGNING_IMPORTANT = setOf(
    JournalOutcome.APPROVED, JournalOutcome.SIGNED, JournalOutcome.SIGN_FAILED, JournalOutcome.DEVICE_FAULT,
    JournalOutcome.DECLINED, JournalOutcome.DECLINED_BY_RULE, JournalOutcome.JOURNAL_REFUSED,
)

/** A kind of action, with the outcomes it may end in and those of them the "Important" filter keeps. */
enum class JournalKind(val code: Int, val outcomes: Set<JournalOutcome>, val important: Set<JournalOutcome>) {
    TX_SIGN(1, SIGNING_OUTCOMES, SIGNING_IMPORTANT),
    TX_BROADCAST(2, setOf(JournalOutcome.REPORTED), emptySet()),
    MSG_SIGN(3, SIGNING_OUTCOMES, SIGNING_IMPORTANT),
    PAIR(4, setOf(JournalOutcome.PAIRED, JournalOutcome.SAS_REFUSED, JournalOutcome.REFUSED_BY_PHONE)),
    UNPAIR(5, setOf(JournalOutcome.FORGOTTEN, JournalOutcome.UNPAIRED_BY_DESKTOP)),
    WALLET_SHARE(
        6, setOf(JournalOutcome.SHARED, JournalOutcome.WITHDRAWN_BY_PERSON, JournalOutcome.WITHDRAWN_BY_DESKTOP),
    ),
    WALLET_ADD(7, setOf(JournalOutcome.CREATED, JournalOutcome.IMPORTED)),
    WALLET_RENAME(8, setOf(JournalOutcome.RENAMED), emptySet()),
    WALLET_DELETE(9, setOf(JournalOutcome.DELETED)),
    ADDRESS_VERIFY(
        10,
        setOf(
            JournalOutcome.CONFIRMED, JournalOutcome.CANCELLED, JournalOutcome.TIMED_OUT,
            JournalOutcome.LINK_CLOSED, JournalOutcome.APP_LOCKED, JournalOutcome.ABANDONED,
        ),
        emptySet(),
    ),
    UNLOCK_LOCKOUT(11, setOf(JournalOutcome.LOCKED_OUT)),
    STORAGE_RESET(12, setOf(JournalOutcome.RESET)),
    JOURNAL_GAP(13, setOf(JournalOutcome.LOST)),
    PASSWORD_CHANGE(14, setOf(JournalOutcome.DONE)),
    PHRASE_SHOWN(15, setOf(JournalOutcome.DONE)),
    AUTO_CONFIRM(16, setOf(JournalOutcome.SIGNED)),
    META_CONFIRM(17, setOf(JournalOutcome.CONFIRMED, JournalOutcome.DECLINED)),
    WALLET_MARK(18, setOf(JournalOutcome.MARKED_COLD, JournalOutcome.MARKED_HOT), emptySet()),
    ;

    /** A kind whose every outcome is important. */
    constructor(code: Int, outcomes: Set<JournalOutcome>) : this(code, outcomes, outcomes)

    companion object {
        private val byCode = entries.associateBy { it.code }

        /** The kind written as [code], or null for a code this build does not know. */
        fun of(code: Int): JournalKind? = byCode[code]
    }
}

/** Where a field may stand: on the entry, in one of its items, or in both. */
enum class FieldScope { ENTRY, ITEM, BOTH }

/** A field an entry or an item may keep. A [text] field holds at most [bound] UTF-16 units; a longer value is cut
 * with a mark by [JournalRecord.of], never refused. In an entry that would not fit [JournalCodec.MAX_ENTRY_BYTES],
 * [bound] counts UTF-8 bytes instead. */
enum class JournalField(val code: Int, val text: Boolean, val bound: Int, val scope: FieldScope) {
    WALLET_ID(1, true, 64, FieldScope.BOTH),
    WALLET_NAME(2, true, NAME_BOUND, FieldScope.BOTH),
    PEER_ID(3, true, 64, FieldScope.ENTRY),
    PEER_NAME(4, true, NAME_BOUND, FieldScope.ENTRY),
    TRANSPORT(5, false, 0, FieldScope.ENTRY),
    REQ_ID(6, false, 0, FieldScope.ENTRY),
    NETWORK(7, true, 128, FieldScope.BOTH),
    NETWORK_TITLE(8, true, NAME_BOUND, FieldScope.BOTH),
    REF_SEQ(9, false, 0, FieldScope.ENTRY),
    RULE_TEXT(10, true, TEXT_BOUND, FieldScope.ENTRY),
    MESSAGE_KIND(11, true, 32, FieldScope.ENTRY),
    MESSAGE_BYTES(12, false, 0, FieldScope.ENTRY),
    MESSAGE_SHA256(13, true, 64, FieldScope.ENTRY),
    MESSAGE_EXCERPT(14, true, TEXT_BOUND, FieldScope.ENTRY),
    OLD_NAME(15, true, NAME_BOUND, FieldScope.ENTRY),
    NEW_NAME(16, true, NAME_BOUND, FieldScope.ENTRY),
    SEED_MODE(17, true, 32, FieldScope.ENTRY),
    ADDRESS(18, true, ADDRESS_BOUND, FieldScope.BOTH),
    URN(19, true, 256, FieldScope.BOTH),
    FAILURES(20, false, 0, FieldScope.ENTRY),
    WAIT_MS(21, false, 0, FieldScope.ENTRY),
    EPOCH_FOUND(22, false, 0, FieldScope.ENTRY),
    EPOCH_WRITTEN(23, false, 0, FieldScope.ENTRY),
    COUNT(24, false, 0, FieldScope.ENTRY),
    GAP_REASON(25, false, 0, FieldScope.ENTRY),
    TX_HASH(26, true, 128, FieldScope.ENTRY),
    CONTRACT_VERSION(27, true, 32, FieldScope.BOTH),
    ITEMS_TOTAL(28, false, 0, FieldScope.ENTRY),
    JOURNAL_FAULT(29, false, 0, FieldScope.ENTRY),
    FROM(40, true, ADDRESS_BOUND, FieldScope.ITEM),
    TO(41, true, ADDRESS_BOUND, FieldScope.ITEM),
    AMOUNT(42, true, FIGURE_BOUND, FieldScope.ITEM),
    UNIT(43, true, 32, FieldScope.ITEM),
    CONTRACT(44, true, ADDRESS_BOUND, FieldScope.ITEM),
    FEE(45, true, FEE_BOUND, FieldScope.ITEM),
    DIGEST(46, true, 128, FieldScope.ITEM),
    FINDINGS(47, true, 256, FieldScope.ITEM),
    ;

    /** Whether this field may stand on an entry ([item] false) or in an item ([item] true). */
    fun allowedIn(item: Boolean): Boolean = scope == FieldScope.BOTH || (scope == FieldScope.ITEM) == item

    companion object {
        private val byCode = entries.associateBy { it.code }

        /** The field written as [code], or null for a code this build does not know. */
        fun of(code: Int): JournalField? = byCode[code]
    }
}

const val NAME_BOUND = 64
const val TEXT_BOUND = 512
const val ADDRESS_BOUND = 128

/** An amount in smallest units, kept whole: no chain here states an amount wider than a uint256, whose largest
 * value has 78 digits. A figure past it can only be malformed, and is cut with its mark. */
const val FIGURE_BOUND = 78

/** A fee in smallest units, kept whole: a fee cap is a gas price times a gas limit, and a uint256 price (at most
 * 78 digits) times a uint64 limit (at most 20) has at most 98 digits. */
const val FEE_BOUND = 98

/** The mark a cut text ends with. */
const val CUT_MARK = '…'

/** One item of an entry: a signed address, a wallet shared at pairing. Its maps hold only item-scoped fields. */
data class JournalItem(val texts: Map<JournalField, String> = emptyMap(), val numbers: Map<JournalField, Long> = emptyMap())

/** What happened, before the store gives it its place: the phone's clock in [atMs], the [kind], its [outcome] and
 * the fields. Build it with [of], which cuts what is too long. */
data class JournalRecord(
    val atMs: Long,
    val kind: JournalKind,
    val outcome: JournalOutcome,
    val texts: Map<JournalField, String> = emptyMap(),
    val numbers: Map<JournalField, Long> = emptyMap(),
    val items: List<JournalItem> = emptyList(),
) {
    init {
        require(outcome in kind.outcomes) { "journal: $kind does not end in $outcome" }
        require(items.size <= MAX_ITEMS) { "journal: ${items.size} items" }
        checkFields(texts, numbers, item = false)
        items.forEach { checkFields(it.texts, it.numbers, item = true) }
    }

    /** Whether the "Important" filter keeps this record. */
    val important: Boolean get() = outcome in kind.important

    companion object {
        const val MAX_ITEMS = 16

        /** A record whose texts are cut to their bounds with [CUT_MARK] and whose items past [MAX_ITEMS] are
         * dropped, their full count kept. It never refuses on length and always fits one entry. */
        fun of(
            atMs: Long,
            kind: JournalKind,
            outcome: JournalOutcome,
            texts: Map<JournalField, String> = emptyMap(),
            numbers: Map<JournalField, Long> = emptyMap(),
            items: List<JournalItem> = emptyList(),
        ): JournalRecord {
            val kept = items.take(MAX_ITEMS).map { JournalItem(cutAll(it.texts), it.numbers) }
            val counted = if (items.size > MAX_ITEMS) numbers + (JournalField.ITEMS_TOTAL to items.size.toLong()) else numbers
            val record = JournalRecord(atMs, kind, outcome, cutAll(texts), counted, kept)
            if (JournalCodec.encodedSize(record) <= JournalCodec.MAX_ENTRY_BYTES) return record
            return record.copy(
                texts = cutAllBytes(record.texts),
                items = record.items.map { it.copy(texts = cutAllBytes(it.texts)) },
            )
        }

        /** [value] cut to [bound] UTF-16 units, the last one [CUT_MARK]; a surrogate pair is never split. */
        fun cut(value: String, bound: Int): String {
            if (value.length <= bound) return value
            var end = bound - 1
            if (end > 0 && Character.isHighSurrogate(value[end - 1])) end--
            return value.substring(0, end) + CUT_MARK
        }

        /** [value] cut to at most [bound] bytes of UTF-8, the last character [CUT_MARK]; cut between code points,
         * so neither a character nor a surrogate pair is ever split. A value within [bound] bytes is returned as
         * is. */
        fun cutBytes(value: String, bound: Int): String {
            if (value.toByteArray(Charsets.UTF_8).size <= bound) return value
            val room = bound - utf8Size(CUT_MARK.code)
            var bytes = 0
            var end = 0
            while (end < value.length) {
                val point = value.codePointAt(end)
                bytes += utf8Size(point)
                if (bytes > room) break
                end += Character.charCount(point)
            }
            return value.substring(0, end) + CUT_MARK
        }

        // As the encoder writes it: a lone surrogate becomes one replacement byte.
        private fun utf8Size(point: Int): Int = when {
            point < 0x80 -> 1
            point < 0x800 -> 2
            point in Character.MIN_SURROGATE.code..Character.MAX_SURROGATE.code -> 1
            point < 0x10000 -> 3
            else -> 4
        }

        private fun cutAllBytes(texts: Map<JournalField, String>): Map<JournalField, String> =
            texts.mapValues { (field, value) -> cutBytes(value, field.bound) }

        private fun cutAll(texts: Map<JournalField, String>): Map<JournalField, String> =
            texts.mapValues { (field, value) -> if (field.text) cut(value, field.bound) else value }

        private fun checkFields(texts: Map<JournalField, String>, numbers: Map<JournalField, Long>, item: Boolean) {
            texts.forEach { (f, v) ->
                require(f.text && f.allowedIn(item)) { "journal: $f is not a text here" }
                require(v.length <= f.bound) { "journal: $f is over its bound" }
            }
            numbers.keys.forEach { f -> require(!f.text && f.allowedIn(item)) { "journal: $f is not a number here" } }
            require(texts.keys.none { it in numbers }) { "journal: a field twice" }
        }
    }
}

/** A record in its place: [seq] orders the journal, never the clock. */
data class JournalEntry(val seq: Long, val record: JournalRecord)
