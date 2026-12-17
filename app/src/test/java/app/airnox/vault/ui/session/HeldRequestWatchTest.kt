package app.airnox.vault.ui.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The held request's deadline, kept by the controller: OPENED within a minute of its arrival, then the decision
 * window from the opening. */
class HeldRequestWatchTest {

    private class Recording : HeldRequestAnnouncer {
        val held = mutableListOf<Triple<HeldKind, Long, Long>>()
        val ended = mutableListOf<Pair<Long, HeldEnd>>()
        override fun onHeld(kind: HeldKind, token: Long, deadlineAtMs: Long) {
            held += Triple(kind, token, deadlineAtMs)
        }
        override fun onEnded(token: Long, why: HeldEnd) {
            ended += token to why
        }
    }

    private val heard = Recording()
    private val watch = HeldRequestWatch(heard)
    private val t0 = 1_000_000L
    private val window = 60_000L

    @Test
    fun `an unopened request is due exactly one minute after its arrival`() {
        watch.observe(HeldKind.SIGNATURE, 7L, t0)
        assertEquals(listOf(Triple(HeldKind.SIGNATURE, 7L, t0 + 60_000L)), heard.held)
        assertEquals(t0 + 60_000L, watch.deadlineAt(HeldKind.SIGNATURE))
        assertTrue("open for the last millisecond of the minute", watch.expired(t0 + 59_999L).isEmpty())
        assertEquals(listOf(HeldKind.SIGNATURE to 7L), watch.expired(t0 + 60_000L))
    }

    @Test
    fun `a request reads as opened only once its screen was shown, and only for its token`() {
        watch.observe(HeldKind.SIGNATURE, 7L, t0)
        assertFalse(watch.wasOpened(HeldKind.SIGNATURE, 7L))
        watch.opened(HeldKind.SIGNATURE, 7L, t0 + 1_000L, window)
        assertTrue(watch.wasOpened(HeldKind.SIGNATURE, 7L))
        assertFalse(watch.wasOpened(HeldKind.SIGNATURE, 8L))
        assertFalse(watch.wasOpened(HeldKind.VERIFY, 7L))
    }

    @Test
    fun `an opened request gets the whole window from its opening, past the open-by bound`() {
        watch.observe(HeldKind.SIGNATURE, 7L, t0)
        watch.opened(HeldKind.SIGNATURE, 7L, t0 + 59_000L, window)
        assertEquals("the new deadline is announced", Triple(HeldKind.SIGNATURE, 7L, t0 + 119_000L), heard.held.lastOrNull())
        assertTrue("the open-by bound no longer applies", watch.expired(t0 + 61_000L).isEmpty())
        assertTrue(watch.expired(t0 + 118_999L).isEmpty())
        assertEquals(listOf(HeldKind.SIGNATURE to 7L), watch.expired(t0 + 119_000L))
    }

    @Test
    fun `only the first opening counts, and only for the token held`() {
        watch.observe(HeldKind.VERIFY, 3L, t0)
        watch.opened(HeldKind.VERIFY, 4L, t0 + 1_000L, window)
        assertEquals("a stale token moves nothing", t0 + 60_000L, watch.deadlineAt(HeldKind.VERIFY))
        watch.opened(HeldKind.VERIFY, 3L, t0 + 2_000L, window)
        watch.opened(HeldKind.VERIFY, 3L, t0 + 50_000L, window)
        assertEquals(t0 + 62_000L, watch.deadlineAt(HeldKind.VERIFY))
    }

    @Test
    fun `a person who asked for no timeout keeps an opened request for good`() {
        watch.observe(HeldKind.SIGNATURE, 7L, t0)
        watch.opened(HeldKind.SIGNATURE, 7L, t0 + 1_000L, Long.MAX_VALUE)
        assertTrue(watch.expired(t0 + 10 * 60_000L).isEmpty())
        assertEquals(Long.MAX_VALUE, watch.deadlineAt(HeldKind.SIGNATURE))
    }

    @Test
    fun `a request that goes away ends once as closed, and a new one starts its own clock`() {
        watch.observe(HeldKind.SIGNATURE, 7L, t0)
        watch.observe(HeldKind.SIGNATURE, 8L, t0 + 30_000L)
        assertEquals(listOf(7L to HeldEnd.CLOSED), heard.ended)
        assertEquals(t0 + 90_000L, watch.deadlineAt(HeldKind.SIGNATURE))
        watch.observe(HeldKind.SIGNATURE, null, t0 + 31_000L)
        watch.observe(HeldKind.SIGNATURE, null, t0 + 32_000L)
        assertEquals(listOf(7L to HeldEnd.CLOSED, 8L to HeldEnd.CLOSED), heard.ended)
        assertFalse(watch.holdsAny)
        assertNull(watch.deadlineAt(HeldKind.SIGNATURE))
    }

    @Test
    fun `an ended token still on the state is not adopted again`() {
        watch.observe(HeldKind.SIGNATURE, 7L, t0)
        watch.end(HeldKind.SIGNATURE, 7L, HeldEnd.TIMED_OUT)
        watch.observe(HeldKind.SIGNATURE, 7L, t0 + 60_200L)
        assertEquals("announced once", 1, heard.held.size)
        assertEquals(listOf(7L to HeldEnd.TIMED_OUT), heard.ended)
        assertFalse(watch.holdsAny)
    }

    @Test
    fun `the two kinds keep their own clocks, and the signature is due first`() {
        watch.observe(HeldKind.VERIFY, 3L, t0)
        watch.observe(HeldKind.SIGNATURE, 7L, t0 + 1_000L)
        assertEquals(listOf(HeldKind.VERIFY to 3L), watch.expired(t0 + 60_000L))
        assertEquals(listOf(HeldKind.SIGNATURE to 7L, HeldKind.VERIFY to 3L), watch.expired(t0 + 61_000L))
        watch.end(HeldKind.SIGNATURE, 3L, HeldEnd.TIMED_OUT)
        assertTrue("another slot's token ends nothing", heard.ended.isEmpty())
    }

    @Test
    fun `ending everything tells each held request once`() {
        watch.observe(HeldKind.VERIFY, 3L, t0)
        watch.observe(HeldKind.SIGNATURE, 7L, t0)
        watch.endAll(HeldEnd.LOCKED)
        watch.endAll(HeldEnd.CLOSED)
        assertEquals(listOf(7L to HeldEnd.LOCKED, 3L to HeldEnd.LOCKED), heard.ended)
    }

    @Test
    fun `the deadline rule itself`() {
        assertEquals(t0 + HeldRequestWatch.OPEN_BY_MS, HeldRequestWatch.deadline(t0, null, window))
        assertEquals(t0 + 5_000L + window, HeldRequestWatch.deadline(t0, t0 + 5_000L, window))
        assertEquals(60_000L, HeldRequestWatch.OPEN_BY_MS)
    }
}
