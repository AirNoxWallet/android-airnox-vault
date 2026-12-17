package app.airnox.vault.journal

/** Where a hook writes an entry. [record] queues and returns at once and never throws. Never call [recordDurably]
 * on the main thread: it may wait for its deadline. */
interface JournalSink {
    fun record(record: JournalRecord)

    fun recordDurably(record: JournalRecord): DurableResult
}
