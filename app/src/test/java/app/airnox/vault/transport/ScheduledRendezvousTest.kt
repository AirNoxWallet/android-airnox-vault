package app.airnox.vault.transport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The card-free advertisement's two decisions: which UUID a bucket maps to, and when the advertisement may
 * change. The derivation is a fake here. */
class ScheduledRendezvousTest {

    private val own = ByteArray(32) { (0x10 + it).toByte() }
    private val asked = mutableListOf<Pair<Long, ByteArray>>()
    private val rendezvous = ScheduledRendezvous(
        ownStaticPub = own,
        bucketOf = { seconds -> seconds / 300 },
        uuidOf = { bucket, static -> asked += bucket to static; "uuid-for-$bucket" },
    )

    @Test
    fun `the uuid is derived over this phone's own static and the asked bucket`() {
        assertEquals("uuid-for-5924000", rendezvous.uuidFor(5_924_000L))
        assertEquals(1, asked.size)
        assertEquals(5_924_000L, asked[0].first)
        assertTrue(asked[0].second.contentEquals(own))
        // A defensive copy: mutating the caller's array after construction changes nothing this advertises.
        own[0] = 0x7f
        rendezvous.uuidFor(1L)
        assertFalse(asked[1].second.contentEquals(own))
    }

    @Test
    fun `the bucket is whatever the shared arithmetic says`() {
        assertEquals(5_924_000L, rendezvous.bucketAt(1_777_200_000L))
        assertEquals(5_924_001L, rendezvous.bucketAt(1_777_200_300L))
    }

    @Test
    fun `a rolled bucket moves an idle advertisement`() {
        assertTrue(rendezvous.shouldRoll(advertisedBucket = 100L, nowBucket = 101L, busy = false))
    }

    @Test
    fun `the same bucket never rolls, busy or not`() {
        // The ordinary poll, sixty times a bucket: nothing happened, so nothing is rebuilt.
        assertFalse(rendezvous.shouldRoll(advertisedBucket = 100L, nowBucket = 100L, busy = false))
        assertFalse(rendezvous.shouldRoll(advertisedBucket = 100L, nowBucket = 100L, busy = true))
    }

    @Test
    fun `a busy session is never cut for a roll`() {
        // A desktop mid-sync, or a human mid-decision: the peripheral stays; the desktop's neighbour-bucket
        // window keeps the phone findable, and the roll lands on the next poll after the session is idle.
        assertFalse(rendezvous.shouldRoll(advertisedBucket = 100L, nowBucket = 101L, busy = true))
        assertFalse(rendezvous.shouldRoll(advertisedBucket = 100L, nowBucket = 103L, busy = true))
    }

    @Test
    fun `a static of the wrong size is refused at construction`() {
        // A truncated static would advertise a valid-looking uuid no desktop can ever resolve.
        assertThrows(IllegalArgumentException::class.java) {
            ScheduledRendezvous(ByteArray(31), bucketOf = { it }, uuidOf = { _, _ -> "" })
        }
    }
}
