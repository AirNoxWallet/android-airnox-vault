package app.airnox.vault.journal

import app.airnox.vault.crypto.HardwareEnvelope
import app.airnox.vault.crypto.HardwareEnvelopeLockedException
import app.airnox.vault.crypto.SealedDocumentFile
import app.airnox.vault.crypto.holdsDocument
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

/** Why a [JournalGapReason] entry was written: its [code] is stored in [JournalField.GAP_REASON]. */
enum class JournalGapReason(val code: Long) {
    /** The journal key could not be opened by anyone; the entries before this one are gone. */
    KEY_LOST(1),

    /** Entries that could not be written (a full queue, a failed write); [JournalField.COUNT] says how many. */
    NOT_RECORDED(2),
}

/** What [ActionJournal.recordDurably] says. */
sealed class DurableResult {
    data class Written(val entry: JournalEntry) : DurableResult()

    /** Nothing was written, and nothing will be: the caller must not act as if it had been. */
    data class Refused(val cause: Cause) : DurableResult()

    /** Why; [code] is what a [JournalField.JOURNAL_FAULT] keeps. */
    enum class Cause(val code: Long) { KEY_NOT_HELD(1), STORAGE(2), FAULT(3) }
}

/** What [ActionJournal.resize] did. */
sealed interface JournalResize {
    /** The size is in force, and what it deletes went. */
    data object Done : JournalResize

    /** Nothing changed: the size deletes [removed] of the oldest entries now, more than allowed; null: not counted. */
    data class Ask(val removed: Long?) : JournalResize
}

/** The action journal's writer: one thread owns the store, the key file and the pending file. [recordDurably]
 * blocks until the entry is on disk or refuses within its deadline, and a refused entry is never written later. */
class ActionJournal(
    private val dir: File,
    private val key: JournalKey,
    private val keyFile: JournalKeyFile,
    private val pendingEnvelope: HardwareEnvelope,
    private val capacity: () -> Int? = { null },
    private val clock: () -> Long = System::currentTimeMillis,
    private val writer: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, "action-journal") },
) : JournalSink {
    private val store = SegmentedJournalStore(dir, key)
    private val files = SealedDocumentFile("journal pending")
    private val queue = ArrayDeque<Job>()
    private var lost = 0L
    private var entries = DEFAULT_CAPACITY

    private class Job(val record: JournalRecord, val durable: Boolean) {
        val state = AtomicInteger(WAITING)
        val done = CountDownLatch(1)
        @Volatile var result: DurableResult? = null

        fun finish(r: DurableResult) {
            result = r
            done.countDown()
        }
    }

    /** Queue [record]; never blocks, never throws. */
    override fun record(record: JournalRecord) {
        runCatching { writer.execute { enqueue(Job(record, durable = false)) } }
    }

    /** Append [record] and return once it is on disk (the segment and its directory fsynced), or refuse it within
     * [deadlineMs]. */
    fun recordDurably(record: JournalRecord, deadlineMs: Long): DurableResult {
        val job = Job(record, durable = true)
        try {
            writer.execute { enqueue(job) }
        } catch (e: Exception) {
            return DurableResult.Refused(DurableResult.Cause.FAULT)
        }
        if (job.done.await(deadlineMs, TimeUnit.MILLISECONDS)) return job.result!!
        if (job.state.compareAndSet(WAITING, WITHDRAWN)) {
            val cause = if (key.held) DurableResult.Cause.FAULT else DurableResult.Cause.KEY_NOT_HELD
            return DurableResult.Refused(cause)
        }
        job.done.await()
        return job.result!!
    }

    /** [recordDurably] within [DURABLE_DEADLINE_MS]. */
    override fun recordDurably(record: JournalRecord): DurableResult = recordDurably(record, DURABLE_DEADLINE_MS)

    /** Hold the journal key for [password] (copied; the caller keeps its array), creating the journal when there
     * is none, then move in what waited: `pending.bin`, the queue, and a [JournalKind.JOURNAL_GAP] for what was
     * lost. */
    fun openKey(password: CharArray): JournalKeyOutcome {
        val copy = password.copyOf()
        return try {
            writer.submit<JournalKeyOutcome> {
                // the stored size; one that cannot be read leaves the size in force
                runCatching { capacity() }.onSuccess { entries = JournalCapacity.fromStored(it) }
                val outcome = keyFile.open(copy)
                if (outcome == JournalKeyOutcome.RESTARTED) {
                    store.forget()
                    queue.addFirst(Job(gap(JournalGapReason.KEY_LOST, null), durable = false))
                }
                if (key.held) {
                    // what this open writes counts too: pending.bin, the queue, and a gap entry for what was lost
                    val waiting = try {
                        readPending()
                    } catch (e: HardwareEnvelopeLockedException) {
                        null
                    }
                    val writes = (waiting?.size ?: 0) + queue.size + if (lost > 0) 1 else 0
                    entries = maxOf(entries, keepingAll(writes.toLong()))
                    waiting?.let(::mergePending)
                }
                drain()
                outcome
            }.get()
        } finally {
            copy.fill('\u0000')
        }
    }

    /** The app password became [password] while the key is held (a change of password; no screen makes one yet):
     * `key.bin` is re-sealed under it, so the journal stays readable. Returns whether it was; false when the key
     * is not held or the write failed. */
    fun passwordChanged(password: CharArray): Boolean {
        val copy = password.copyOf()
        return try {
            writer.submit<Boolean> {
                key.held && runCatching { keyFile.reseal(copy) }.isSuccess
            }.get()
        } finally {
            copy.fill('\u0000')
        }
    }

    /** Whether the key is held, so entries are being written. */
    val keyHeld: Boolean get() = key.held

    /** The lock: write what is queued (waiting at most [flushMs] behind the writer), then zero the key, then drop
     * the store's cached segment. */
    fun close(flushMs: Long = FLUSH_MS) {
        try {
            writer.submit { drain() }.get(flushMs, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            // the writer is busy (an open's Argon2id): the key closes under it, and the open installs nothing
        } catch (e: Exception) {
            // nothing to flush into
        }
        key.close()
        runCatching { writer.execute { store.forget() } }
    }

    /** Keeps [capacity] entries from now on. A smaller size deletes the oldest entries when they are at most
     * [atMost] (any number when null); else nothing changes and the answer is the count to ask about. Blocking. */
    fun resize(capacity: Int, atMost: Long?): JournalResize {
        require(capacity in JournalCapacity.CHOICES) { "journal: size $capacity" }
        return writer.submit<JournalResize> {
            if (capacity >= entries) {
                entries = capacity
                return@submit JournalResize.Done
            }
            val removed = if (key.held) runCatching { store.removable(capacity) }.getOrNull() else null
            if (atMost != null && (removed == null || removed > atMost)) return@submit JournalResize.Ask(removed)
            entries = capacity
            if (key.held) runCatching { store.trim(capacity) }
            JournalResize.Done
        }.get()
    }

    // The smallest choice that keeps every entry held and the [writes] about to be made; the largest when the journal
    // cannot be read.
    private fun keepingAll(writes: Long): Int =
        runCatching { JournalCapacity.holding(store.keepsAllFrom(writes)) }.getOrDefault(JournalCapacity.CHOICES.last())

    /** Up to [limit] entries passing [filter], newest first, older than [before]; on the writer's thread. */
    fun page(before: Long?, limit: Int, filter: (JournalEntry) -> Boolean = { true }): JournalPage =
        writer.submit<JournalPage> { store.page(before, limit, filter) }.get()

    // Writer thread from here on.

    private fun enqueue(job: Job) {
        if (!job.durable && queue.count { !it.durable } >= QUEUE_BOUND) {
            lost++
            return
        }
        queue.addLast(job)
        drain()
    }

    // Write the queue in order while the key is held; without it, move the pending kinds to pending.bin.
    private fun drain() {
        if (!key.held) {
            parkPending()
            return
        }
        if (lost > 0) {
            val n = lost
            if (append(gap(JournalGapReason.NOT_RECORDED, n)) != null) lost -= n
        }
        while (queue.isNotEmpty()) {
            val job = queue.first()
            if (job.durable && !job.state.compareAndSet(WAITING, TAKEN)) {
                queue.removeFirst()
                continue
            }
            val result = try {
                DurableResult.Written(store.append(job.record, entries))
            } catch (e: JournalKeyUnavailableException) {
                // the key closed under the writer: a durable job is refused now, its waiter may be past its deadline
                if (!job.durable) {
                    parkPending()
                    return
                }
                DurableResult.Refused(DurableResult.Cause.KEY_NOT_HELD)
            } catch (e: IOException) {
                DurableResult.Refused(DurableResult.Cause.STORAGE)
            } catch (e: Exception) {
                DurableResult.Refused(DurableResult.Cause.FAULT)
            }
            queue.removeFirst()
            if (job.durable) job.finish(result) else if (result is DurableResult.Refused) lost++
        }
    }

    private fun append(record: JournalRecord): JournalEntry? = try {
        store.append(record, entries)
    } catch (e: Exception) {
        null
    }

    // The queued records of PENDING_KINDS into pending.bin, oldest first; they stay queued if it cannot be written.
    private fun parkPending() {
        val parked = queue.filter { !it.durable && it.record.kind in PENDING_KINDS }
        if (parked.isEmpty()) return
        val waiting = try {
            readPending()
        } catch (e: HardwareEnvelopeLockedException) {
            return
        }
        try {
            writePending(waiting + parked.map { it.record })
            queue.removeAll(parked)
        } catch (e: Exception) {
            // the phone is locked or the disk refused: they wait in memory
        }
    }

    // pending.bin's [waiting] records into the store, in order, then the file goes. A record that fails stays counted
    // as lost.
    private fun mergePending(waiting: List<JournalRecord>) {
        if (waiting.isEmpty()) return
        waiting.forEach { if (append(it) == null) lost++ }
        files.sweepResidue(dir, PENDING_FILE)
    }

    private fun readPending(): List<JournalRecord> {
        val f = File(dir, PENDING_FILE)
        if (!f.isFile) return emptyList()
        return try {
            JournalCodec.decodeSegment(0, pendingEnvelope.unwrap(f.readBytes())).map { it.record }
        } catch (e: HardwareEnvelopeLockedException) {
            throw e
        } catch (e: Exception) {
            // a bad tag, a malformed or newer record, a read error: set aside, and counted in the next gap entry
            files.archiveCorrupt(f)
            lost++
            emptyList()
        }
    }

    private fun writePending(records: List<JournalRecord>) {
        val entries = records.mapIndexed { i, r -> JournalEntry(i.toLong(), r) }
        files.writeAtomically(File(dir, PENDING_FILE), pendingEnvelope.wrap(JournalCodec.encodeSegment(0, entries)))
    }

    private fun gap(reason: JournalGapReason, count: Long?): JournalRecord = JournalRecord.of(
        clock(), JournalKind.JOURNAL_GAP, JournalOutcome.LOST,
        numbers = buildMap {
            put(JournalField.GAP_REASON, reason.code)
            count?.let { put(JournalField.COUNT, it) }
        },
    )

    companion object {
        const val DEFAULT_CAPACITY = 1024
        const val DURABLE_DEADLINE_MS = 5_000L
        const val FLUSH_MS = 2_000L
        const val QUEUE_BOUND = 256
        const val PENDING_FILE = "pending.bin"

        /** Whether [dir] holds `key.bin` or `pending.bin`, the two files [app.airnox.vault.crypto.JournalEnvelope]
         * seals; the segments are sealed under the journal key instead. */
        fun holdsSealed(dir: File): Boolean =
            holdsDocument(dir) { it == JournalKeyFile.FILE_NAME || it == PENDING_FILE }

        /** The kinds that may wait in `pending.bin`, sealed by the device only: a count, a wait, an epoch. */
        val PENDING_KINDS = setOf(JournalKind.UNLOCK_LOCKOUT, JournalKind.STORAGE_RESET, JournalKind.JOURNAL_GAP)

        private const val WAITING = 0
        private const val TAKEN = 1
        private const val WITHDRAWN = 2
    }
}
