package app.airnox.vault.journal

/** A [JournalSink] that keeps every entry in memory, in the order written, numbering them as the store would.
 * [refuse] makes every durable write refuse with that cause; [beforeDurable] runs inside a durable write, before
 * its answer. */
class RecordingJournalSink(@Volatile var refuse: DurableResult.Cause? = null) : JournalSink {
    private val written = mutableListOf<JournalEntry>()
    private var next = 0L

    @Volatile
    var beforeDurable: (JournalRecord) -> Unit = {}

    /** What was written so far. */
    val entries: List<JournalEntry> get() = synchronized(this) { written.toList() }

    /** The outcomes written so far, in order. */
    val outcomes: List<JournalOutcome> get() = entries.map { it.record.outcome }

    @Synchronized
    override fun record(record: JournalRecord) {
        written += JournalEntry(next++, record)
    }

    override fun recordDurably(record: JournalRecord): DurableResult {
        beforeDurable(record)
        refuse?.let { return DurableResult.Refused(it) }
        val entry = synchronized(this) { JournalEntry(next++, record).also { written += it } }
        return DurableResult.Written(entry)
    }
}
