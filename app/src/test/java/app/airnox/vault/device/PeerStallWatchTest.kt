package app.airnox.vault.device

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The peer-silence watch over a fake clock and a scheduler that records what it was asked to run. */
class PeerStallWatchTest {

    private var now = 1_000L
    private val fired = mutableListOf<StallPhase>()

    private class Job(val dueAt: Long, val block: () -> Unit) {
        var cancelled = false
    }

    private val jobs = mutableListOf<Job>()

    private val schedule: (Long, () -> Unit) -> () -> Unit = { delay, block ->
        val job = Job(now + delay, block)
        jobs += job
        { job.cancelled = true }
    }

    private val watch = PeerStallWatch(nowMs = { now }, schedule = schedule, onStalled = { fired += it })

    /** Advance the clock by [ms] and run every live job that came due, as a looper would. */
    private fun advance(ms: Long) {
        now += ms
        jobs.filter { !it.cancelled && it.dueAt <= now }.forEach { it.cancelled = true; it.block() }
    }

    private fun liveJobs() = jobs.count { !it.cancelled }

    @Test
    fun everyPhaseFiresAtItsLimitAndNotAMillisecondBefore() {
        StallPhase.entries.forEach { phase ->
            val fires = mutableListOf<StallPhase>()
            var clock = 0L
            val w = PeerStallWatch(nowMs = { clock }, schedule = { _, _ -> {} }, onStalled = { fires += it })
            w.arm(phase)
            clock = phase.limitMs - 1
            assertFalse("$phase fired early", w.check())
            assertTrue("$phase is silent before its limit", fires.isEmpty())
            clock = phase.limitMs
            assertTrue("$phase did not fire at its limit", w.check())
            assertEquals(listOf(phase), fires)
        }
    }

    @Test
    fun theScheduledCallbackDecidesFromTheClock() {
        watch.arm(StallPhase.QR_SESSION)
        assertEquals(1, liveJobs())
        advance(StallPhase.QR_SESSION.limitMs - 1)
        assertTrue(fired.isEmpty())
        advance(1)
        assertEquals(listOf(StallPhase.QR_SESSION), fired)
    }

    @Test
    fun progressRestartsTheWindow() {
        watch.arm(StallPhase.BLE_LINK_SILENT)
        advance(44_000L)
        watch.progress()
        advance(44_000L)
        assertFalse(watch.check())
        assertTrue(fired.isEmpty())
        advance(1_000L)
        assertEquals(listOf(StallPhase.BLE_LINK_SILENT), fired)
    }

    @Test
    fun aWindowArmedFromAnEarlierStartWaitsOnlyWhatIsLeft() {
        val start = now
        advance(50_000L)
        watch.arm(StallPhase.SYNC_AFTER_GRANT, sinceMs = start)
        advance(9_999L)
        assertFalse(watch.check())
        assertTrue(fired.isEmpty())
        advance(1L)
        assertEquals(listOf(StallPhase.SYNC_AFTER_GRANT), fired)
    }

    @Test
    fun aWindowArmedFromAStartPastItsLimitFiresAtOnce() {
        val start = now
        advance(StallPhase.SYNC_AFTER_GRANT.limitMs + 5_000L)
        watch.arm(StallPhase.SYNC_AFTER_GRANT, sinceMs = start)
        advance(0L)
        assertEquals(listOf(StallPhase.SYNC_AFTER_GRANT), fired)
    }

    @Test
    fun progressBeforeArmIsInert() {
        watch.progress()
        advance(10 * StallPhase.QR_SESSION.limitMs)
        assertFalse(watch.check())
        assertTrue(fired.isEmpty())
    }

    @Test
    fun armReplacesThePhaseAndItsWindow() {
        watch.arm(StallPhase.QR_SESSION)
        advance(200_000L)
        watch.arm(StallPhase.BLE_DROPPED)
        advance(59_999L)
        assertTrue(fired.isEmpty())
        advance(1L)
        assertEquals(listOf(StallPhase.BLE_DROPPED), fired)
        assertEquals(0, liveJobs())
    }

    @Test
    fun pauseHoldsPastTheLimitAndArmRestarts() {
        watch.arm(StallPhase.QR_SESSION)
        advance(100_000L)
        watch.pause()
        assertEquals(0, liveJobs())
        advance(10 * StallPhase.QR_SESSION.limitMs)
        assertFalse(watch.check())
        watch.progress()
        assertFalse(watch.check())
        assertTrue(fired.isEmpty())
        watch.arm(StallPhase.QR_SESSION)
        advance(StallPhase.QR_SESSION.limitMs - 1)
        assertTrue(fired.isEmpty())
        advance(1L)
        assertEquals(listOf(StallPhase.QR_SESSION), fired)
    }

    @Test
    fun itFiresOnceAndThenDoesNothing() {
        watch.arm(StallPhase.NFC_SILENT)
        advance(StallPhase.NFC_SILENT.limitMs)
        assertTrue(watch.check())
        watch.arm(StallPhase.NFC_SILENT)
        watch.progress()
        assertEquals("a fired watch schedules nothing", 0, liveJobs())
        advance(10 * StallPhase.NFC_SILENT.limitMs)
        assertTrue(watch.check())
        assertEquals(listOf(StallPhase.NFC_SILENT), fired)
        assertEquals(0, liveJobs())
    }

    @Test
    fun nothingFiresAfterEnd() {
        watch.arm(StallPhase.QR_PAIRING)
        watch.end()
        assertEquals(0, liveJobs())
        advance(10 * StallPhase.QR_PAIRING.limitMs)
        assertFalse(watch.check())
        watch.arm(StallPhase.QR_PAIRING)
        advance(10 * StallPhase.QR_PAIRING.limitMs)
        assertFalse(watch.check())
        assertTrue(fired.isEmpty())
    }

    @Test
    fun aLateSchedulerCallAfterEndIsInert() {
        watch.arm(StallPhase.NFC_TAP)
        val job = jobs.single()
        watch.end()
        now += 10 * StallPhase.NFC_TAP.limitMs
        job.block()
        assertTrue(fired.isEmpty())
    }

    @Test
    fun aStaleCallbackAfterAPauseIsVoid() {
        watch.arm(StallPhase.QR_SESSION)
        val stale = jobs.single()
        watch.pause()
        advance(100_000L)
        watch.arm(StallPhase.QR_SESSION)
        now += StallPhase.QR_SESSION.limitMs - 1
        stale.block()
        assertTrue(fired.isEmpty())
        assertEquals("the stale callback scheduled nothing", 2, jobs.size)
    }

    @Test
    fun progressKeepsOneCallbackThatSleepsForWhatIsLeft() {
        watch.arm(StallPhase.BLE_LINK_SILENT)
        advance(30_000L)
        repeat(5) { watch.progress() }
        assertEquals(1, liveJobs())
        advance(15_000L)
        assertTrue(fired.isEmpty())
        assertEquals(30_000L, jobs.single { !it.cancelled }.dueAt - now)
    }

    @Test
    fun aClockJumpFiresOnce() {
        watch.arm(StallPhase.BLE_SESSION_IDLE)
        now += 100 * StallPhase.BLE_SESSION_IDLE.limitMs
        assertTrue(watch.check())
        assertTrue(watch.check())
        jobs.forEach { it.block() }
        assertEquals(listOf(StallPhase.BLE_SESSION_IDLE), fired)
    }

    @Test
    fun anInjectedLimitReplacesThePhaseValue() {
        val w = PeerStallWatch(nowMs = { now }, schedule = schedule, onStalled = { fired += it }, limitMs = { 500L })
        w.arm(StallPhase.QR_SESSION)
        advance(499L)
        assertTrue(fired.isEmpty())
        advance(1L)
        assertEquals(listOf(StallPhase.QR_SESSION), fired)
    }

    @Test
    fun theValuesAreTheDecidedOnes() {
        assertEquals(180_000L, StallPhase.QR_PAIRING.limitMs)
        assertEquals(120_000L, StallPhase.NFC_TAP.limitMs)
        assertEquals(30_000L, StallPhase.NFC_SILENT.limitMs)
        assertEquals(60_000L, StallPhase.SYNC_AFTER_GRANT.limitMs)
        assertEquals(240_000L, StallPhase.QR_SESSION.limitMs)
        assertEquals(120_000L, StallPhase.BLE_CARD_UNANSWERED.limitMs)
        assertEquals(45_000L, StallPhase.BLE_LINK_SILENT.limitMs)
        assertEquals(240_000L, StallPhase.BLE_SESSION_IDLE.limitMs)
        assertEquals(60_000L, StallPhase.BLE_DROPPED.limitMs)
    }
}
