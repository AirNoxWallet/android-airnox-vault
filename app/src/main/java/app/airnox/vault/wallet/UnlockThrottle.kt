package app.airnox.vault.wallet

import android.content.ContentResolver
import android.os.SystemClock
import android.provider.Settings
import app.airnox.vault.journal.ActionJournals
import app.airnox.vault.journal.ActionRecords
import app.airnox.vault.journal.JournalSink
import app.airnox.vault.journal.recordQuietly
import java.io.IOException
import kotlin.math.min

/** One record of the unlock ledger: [failures] wrong passwords since the last success, and when the last was
 * counted, as the boot it happened in ([boot]) and the milliseconds since that boot ([atElapsedMs]). */
data class AttemptRecord(val failures: Int, val boot: Int, val atElapsedMs: Long)

/** The durable home of the [AttemptRecord]. */
interface AttemptLedgerStore {
    /** The record, null when none was ever written; throws [LedgerLockedException] while the device is locked, and
     * any other exception when one was written and cannot be read back as written. */
    fun read(): AttemptRecord?

    /** Replace the record, durably, so an older copy of it no longer reads; [LedgerLockedException] while locked. */
    fun write(record: AttemptRecord)
}

/** The ledger cannot be read or written while the device is locked: no sign of tampering, and nothing was changed. */
class LedgerLockedException(cause: Throwable? = null) : IOException("unlock attempts: the device is locked", cause)

/** The two clocks the delay is counted on: neither moves when the user changes the date. */
interface ThrottleClock {
    fun elapsedMs(): Long
    fun boot(): Int
}

/** The app password's failed-attempt counter and its growing delay. An attempt is counted when it starts, so
 * killing the app does not give it back. The fifth wrong password in a row and every later one is journaled. */
class UnlockThrottle(
    private val store: AttemptLedgerStore,
    private val clock: ThrottleClock,
    private val journal: () -> JournalSink? = { ActionJournals.journal },
    private val wallClock: () -> Long = System::currentTimeMillis,
) {
    private var before: AttemptRecord? = null

    // The count [begin] wrote for the attempt in flight.
    private var counted: Int? = null

    /** Milliseconds before the next attempt may start; 0 when it may start now. Throws [LedgerLockedException]
     * while the device is locked, and what the store's write throws when a record is re-anchored. */
    @Synchronized
    fun remainingMs(): Long = remainingOf(current())

    /** Start an attempt: returns 0 and counts it as a failure until it settles, or the milliseconds still to wait
     * and counts nothing. Throws [LedgerLockedException] while the device is locked, counting nothing, and what
     * the store's write throws. */
    @Synchronized
    fun begin(): Long {
        val now = current()
        val wait = remainingOf(now)
        if (wait > 0) return wait
        before = now
        counted = now.failures + 1
        store.write(AttemptRecord(now.failures + 1, clock.boot(), clock.elapsedMs()))
        return 0
    }

    /** The attempt tested the password and it was wrong: the count [begin] wrote stands. When it makes the next
     * attempt wait, the lockout is recorded. Never throws for the journal. */
    @Synchronized
    fun failed() {
        val failures = counted ?: return
        before = null
        counted = null
        val wait = delayAfter(failures)
        if (wait > 0) recordQuietly(journal) { ActionRecords.lockedOut(wallClock(), failures, wait) }
    }

    /** The attempt opened the vault: the counter is cleared. */
    @Synchronized
    fun succeeded() {
        before = null
        counted = null
        store.write(AttemptRecord(0, clock.boot(), clock.elapsedMs()))
    }

    /** The attempt did not test the password: the record goes back to what it was before [begin]. */
    @Synchronized
    fun notCounted() {
        before?.let { store.write(it) }
        before = null
        counted = null
    }

    private fun remainingOf(r: AttemptRecord): Long {
        val delay = delayAfter(r.failures)
        if (delay == 0L) return 0
        return (delay - (clock.elapsedMs() - r.atElapsedMs)).coerceIn(0L, delay)
    }

    // The record as of now: unreadable reads as the first delayed failure, and one from another boot (or from a clock
    // that went back) is re-anchored here so its delay starts again in full. A ledger the locked device cannot open
    // is no verdict: it throws, and nothing is written.
    private fun current(): AttemptRecord {
        val read = try {
            store.read()
        } catch (e: LedgerLockedException) {
            throw e
        } catch (e: Exception) {
            AttemptRecord(FREE_FAILURES + 1, boot = UNREAD, atElapsedMs = 0L) // never this boot: anchored below
        } ?: return AttemptRecord(0, clock.boot(), clock.elapsedMs())
        if (read.boot == clock.boot() && read.atElapsedMs <= clock.elapsedMs()) return read
        val anchored = read.copy(boot = clock.boot(), atElapsedMs = clock.elapsedMs())
        store.write(anchored)
        return anchored
    }

    companion object {
        const val FREE_FAILURES = 4
        const val FIRST_DELAY_MS = 30_000L
        const val MAX_DELAY_MS = 3_600_000L
        private const val UNREAD = Int.MIN_VALUE

        /** The wait the next attempt owes after [failures] wrong passwords in a row. */
        fun delayAfter(failures: Int): Long {
            if (failures <= FREE_FAILURES) return 0
            val doublings = min(failures - FREE_FAILURES - 1, 20)
            return min(FIRST_DELAY_MS shl doublings, MAX_DELAY_MS)
        }
    }
}

/** The device's clocks: the time since boot, and the boot count (Settings.Global.BOOT_COUNT; 0 where absent). */
class SystemThrottleClock(private val resolver: ContentResolver) : ThrottleClock {
    override fun elapsedMs(): Long = SystemClock.elapsedRealtime()

    override fun boot(): Int = Settings.Global.getInt(resolver, Settings.Global.BOOT_COUNT, 0)
}
