package app.airnox.vault.ui.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** A parked value goes to the claim under its own key and to nobody else, and every way it is not claimed releases
 * it exactly once. The clock is a list of scheduled blocks run by hand. */
class RecreationKeepTest {

    private class Timers {
        val pending = mutableListOf<Pair<Long, () -> Unit>>()
        val cancelled = mutableListOf<() -> Unit>()

        fun schedule(delayMs: Long, block: () -> Unit): () -> Unit {
            val entry = delayMs to block
            pending += entry
            return { pending.remove(entry); cancelled += block }
        }

        fun fireAll() = pending.toList().also { pending.clear() }.forEach { it.second() }
    }

    private val timers = Timers()
    private val keep = RecreationKeep(timers::schedule)
    private val released = mutableListOf<String>()

    private fun park(value: String, key: Any = "k1", slot: String = "slot") =
        keep.park(slot, key, value) { released += value }

    @Test
    fun aClaimUnderTheSameKeyGetsTheParkedValueAndNothingIsReleased() {
        park("controller")
        assertEquals("the claim window is the documented one", RecreationKeep.CLAIM_MS, timers.pending.single().first)

        assertSame("controller", keep.claim<String>("slot", "k1"))
        assertTrue("a claimed value was released", released.isEmpty())
        assertTrue("the claim left its expiry running", timers.pending.isEmpty())
        assertNull("a value is claimed once", keep.claim<String>("slot", "k1"))
    }

    @Test
    fun aClaimUnderAnotherKeyReleasesTheParkedValueAndGetsNothing() {
        park("controller", key = listOf("desk-a", 0))

        assertNull(keep.claim<String>("slot", listOf("desk-b", 0)))
        assertEquals(listOf("controller"), released)
        assertNull("the refused value stayed parked", keep.claim<String>("slot", listOf("desk-a", 0)))
        assertEquals("released once", 1, released.size)
    }

    @Test
    fun keysCompareByValueSoARebuiltKeyStillClaims() {
        park("controller", key = listOf("desk-a", "uuid", 3))
        assertSame("controller", keep.claim<String>("slot", listOf("desk-a", "uuid", 3)))
    }

    @Test
    fun aValueNobodyClaimsIsReleasedWhenTheWindowEnds() {
        park("controller")
        timers.fireAll()

        assertEquals(listOf("controller"), released)
        assertNull("an expired value can still be claimed", keep.claim<String>("slot", "k1"))
    }

    @Test
    fun aSecondParkInTheSameSlotReleasesTheFirstAndOnlyTheSecondExpires() {
        park("first")
        park("second")
        assertEquals(listOf("first"), released)
        assertEquals("the first value's expiry outlived it", 1, timers.pending.size)

        timers.fireAll()
        assertEquals(listOf("first", "second"), released)
    }

    @Test
    fun anExpiryThatFiresAfterAClaimReleasesNothing() {
        park("controller")
        val stale = timers.pending.single().second
        keep.claim<String>("slot", "k1")

        stale()
        assertTrue("an expiry released a value the rebuilt screen holds", released.isEmpty())
    }

    @Test
    fun slotsAreIndependent() {
        park("controller", slot = "responder")
        park("notifier", slot = "notifier")

        assertSame("notifier", keep.claim<String>("notifier", "k1"))
        assertSame("controller", keep.claim<String>("responder", "k1"))
        assertTrue(released.isEmpty())
    }

    @Test
    fun releasingEverythingForATestReleasesEachParkedValueOnce() {
        park("controller", slot = "responder")
        park("notifier", slot = "notifier")
        keep.releaseAllForTest()

        assertEquals(setOf("controller", "notifier"), released.toSet())
        assertEquals(2, released.size)
        assertTrue(timers.pending.isEmpty())
    }
}
