package app.airnox.vault.wallet

import app.airnox.vault.journal.JournalField
import app.airnox.vault.journal.JournalKind
import app.airnox.vault.journal.JournalOutcome
import app.airnox.vault.journal.RecordingJournalSink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** The failed-attempt counter: free typos, a doubling wait, counted at the start, kept across restarts. */
class UnlockThrottleTest {
    private class Store : AttemptLedgerStore {
        var record: AttemptRecord? = null
        var unreadable = false
        var locked = false
        var writes = 0
        override fun read(): AttemptRecord? {
            if (locked) throw LedgerLockedException()
            return if (unreadable) throw IOException("tampered") else record
        }
        override fun write(record: AttemptRecord) {
            this.record = record
            unreadable = false
            writes++
        }
    }

    private class Clock(var elapsed: Long = 1_000_000L, var bootCount: Int = 7) : ThrottleClock {
        override fun elapsedMs() = elapsed
        override fun boot() = bootCount
    }

    private val store = Store()
    private val clock = Clock()
    private val throttle = UnlockThrottle(store, clock)

    private fun fail(times: Int) = repeat(times) {
        assertEquals(0L, throttle.begin())
        clock.elapsed += UnlockThrottle.MAX_DELAY_MS // past any wait, so each attempt may start
    }

    @Test fun theDelayScheduleDoublesFromTheFifthFailure() {
        assertEquals(listOf(0L, 0L, 0L, 0L, 0L), (0..4).map { UnlockThrottle.delayAfter(it) })
        assertEquals(30_000L, UnlockThrottle.delayAfter(5))
        assertEquals(60_000L, UnlockThrottle.delayAfter(6))
        assertEquals(1_920_000L, UnlockThrottle.delayAfter(11))
        assertEquals(3_600_000L, UnlockThrottle.delayAfter(12))
        assertEquals(3_600_000L, UnlockThrottle.delayAfter(Int.MAX_VALUE))
    }

    @Test fun anAttemptIsCountedWhenItBegins() {
        assertEquals(0L, throttle.begin())
        assertEquals(1, store.record?.failures)
    }

    @Test fun theFifthFailureMakesTheNextAttemptWait() {
        repeat(4) { assertEquals(0L, throttle.begin()) }
        assertEquals(0L, throttle.remainingMs())
        assertEquals(0L, throttle.begin())
        assertEquals(30_000L, throttle.remainingMs())
        val before = store.record
        assertEquals(30_000L, throttle.begin()) // refused, and nothing counted
        assertEquals(before, store.record)
        clock.elapsed += 29_000L
        assertEquals(1_000L, throttle.remainingMs())
        clock.elapsed += 1_000L
        assertEquals(0L, throttle.begin())
        assertEquals(6, store.record?.failures)
        assertEquals(60_000L, throttle.remainingMs())
    }

    @Test fun aSuccessClearsTheCount() {
        fail(6)
        assertEquals(0L, throttle.begin())
        throttle.succeeded()
        assertEquals(0, store.record?.failures)
        assertEquals(0L, throttle.remainingMs())
    }

    @Test fun anAttemptThatDidNotTestThePasswordIsGivenBack() {
        fail(3)
        val before = store.record
        assertEquals(0L, throttle.begin())
        throttle.notCounted()
        assertEquals(before, store.record)
    }

    @Test fun notCountedWithNoAttemptWritesNothing() {
        val writes = store.writes
        throttle.notCounted()
        assertEquals(writes, store.writes)
    }

    @Test fun aRestartOfTheAppContinuesTheWait() {
        repeat(5) { throttle.begin() }
        clock.elapsed += 10_000L
        assertEquals(20_000L, UnlockThrottle(store, clock).remainingMs())
    }

    @Test fun aKillMidAttemptStaysCounted() {
        repeat(5) { throttle.begin() } // the fifth never settles: the process died during the check
        assertEquals(30_000L, UnlockThrottle(store, clock).remainingMs())
    }

    @Test fun aRebootStartsTheWaitAgainInFull() {
        fail(5)
        assertEquals(0L, throttle.begin()) // the sixth failure: a minute owed
        clock.elapsed = 5_000L
        clock.bootCount++
        val after = UnlockThrottle(store, clock)
        assertEquals(60_000L, after.remainingMs())
        clock.elapsed += 59_000L
        assertEquals(1_000L, after.remainingMs())
    }

    @Test fun aClockThatWentBackStartsTheWaitAgain() {
        repeat(5) { throttle.begin() }
        clock.elapsed -= 100_000L
        assertEquals(30_000L, throttle.remainingMs())
    }

    @Test fun anUnreadableLedgerReadsAsTheFirstDelayedFailure() {
        store.unreadable = true
        assertEquals(30_000L, throttle.remainingMs())
        assertEquals(UnlockThrottle.FREE_FAILURES + 1, store.record?.failures)
        assertEquals(30_000L, throttle.begin())
    }

    // The journal's side: a wrong password that settles as one.
    private val sink = RecordingJournalSink()
    private val journaled = UnlockThrottle(store, clock, journal = { sink }, wallClock = { 99L })

    private fun wrong(times: Int) = repeat(times) {
        assertEquals(0L, journaled.begin())
        journaled.failed()
        clock.elapsed += UnlockThrottle.MAX_DELAY_MS
    }

    @Test fun theFirstFourWrongPasswordsAreTyposAndWriteNothing() {
        wrong(4)
        assertTrue(sink.entries.isEmpty())
    }

    @Test fun theFifthWrongPasswordWritesOneLockoutAndEachAfterItOneMore() {
        wrong(5)
        val r = sink.entries.single().record
        assertEquals(JournalKind.UNLOCK_LOCKOUT to JournalOutcome.LOCKED_OUT, r.kind to r.outcome)
        assertEquals(mapOf(JournalField.FAILURES to 5L, JournalField.WAIT_MS to 30_000L), r.numbers)
        assertEquals(99L, r.atMs)
        wrong(1)
        assertEquals(listOf(5L, 6L), sink.entries.map { it.record.numbers[JournalField.FAILURES] })
        assertEquals(60_000L, sink.entries[1].record.numbers[JournalField.WAIT_MS])
    }

    @Test fun aFifthAttemptThatOpensOrDidNotTestThePasswordWritesNothing() {
        wrong(4)
        assertEquals(0L, journaled.begin())
        journaled.notCounted()
        assertEquals(0L, journaled.begin())
        journaled.succeeded()
        journaled.failed() // settled already: nothing in flight
        assertTrue(sink.entries.isEmpty())
    }

    @Test fun aRefusedAttemptIsNotAWrongPassword() {
        wrong(4)
        assertEquals(0L, journaled.begin())
        journaled.failed()
        assertEquals(30_000L, journaled.begin()) // still waiting: refused
        journaled.failed()
        assertEquals("the waiting attempt never tested a password", 1, sink.entries.size)
    }

    @Test fun aFaultyJournalNeverFailsTheCount() {
        val faulty = UnlockThrottle(store, clock, journal = { throw IllegalStateException("no journal") })
        repeat(5) {
            assertEquals(0L, faulty.begin())
            faulty.failed()
            clock.elapsed += UnlockThrottle.MAX_DELAY_MS
        }
        assertEquals(5, store.record?.failures)
    }

    @Test fun aFreshDeviceWaitsForNothing() {
        assertEquals(0L, throttle.remainingMs())
        assertTrue(store.record == null)
    }

    @Test fun aLedgerTheLockedDeviceCannotOpenIsNoVerdictAndNothingIsWritten() {
        fail(2)
        val written = store.writes
        store.locked = true // the read refuses; a write would go through (the device unlocked after the read)
        val wait = runCatching { throttle.remainingMs() }
        val attempt = runCatching { throttle.begin() }
        store.locked = false
        assertEquals(written, store.writes)
        assertEquals(2, store.record?.failures)
        assertTrue(wait.exceptionOrNull() is LedgerLockedException)
        assertTrue(attempt.exceptionOrNull() is LedgerLockedException)
    }
}
