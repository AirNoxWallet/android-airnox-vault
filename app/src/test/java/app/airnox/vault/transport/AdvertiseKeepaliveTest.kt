package app.airnox.vault.transport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The advertisement keepalive policy: WHILE OPEN AND UNOCCUPIED, RE-ARM. */
class AdvertiseKeepaliveTest {

    private var clock = 0L

    private fun keepalive(intervalMs: Long = 10_000L) = AdvertiseKeepalive(intervalMs) { clock }

    @Test
    fun constructionRejectsANonPositiveInterval() {
        assertThrows(IllegalArgumentException::class.java) { AdvertiseKeepalive(0L) { clock } }
        assertThrows(IllegalArgumentException::class.java) { AdvertiseKeepalive(-1L) { clock } }
    }

    @Test
    fun nothingIsDueBeforeTheFirstOpen() {
        val k = keepalive()
        assertNull(k.delayUntilDue())
        assertFalse(k.tick())
    }

    @Test
    fun anOpenUnoccupiedPeripheralReArmsEveryInterval() {
        val k = keepalive()
        k.opened()
        assertEquals(10_000L, k.delayUntilDue())

        clock = 9_999L
        assertFalse("an early tick re-arms nothing", k.tick())
        assertEquals("and it does not move the schedule", 1L, k.delayUntilDue())

        clock = 10_000L
        assertTrue(k.tick())
        assertEquals(10_000L, k.delayUntilDue())

        clock = 20_000L
        assertTrue("and it keeps going: the consuming link may never announce itself", k.tick())
        assertEquals(10_000L, k.delayUntilDue())
    }

    @Test
    fun anOccupiedPeripheralNeverReArms() {
        val k = keepalive()
        k.opened()
        k.centralAttached()
        assertNull("nothing is scheduled while a central is served", k.delayUntilDue())

        clock = 60_000L
        assertFalse(k.tick())
        assertNull(k.delayUntilDue())
    }

    @Test
    fun aCentralLeavingMakesTheAdvertisementDueAtOnce() {
        val k = keepalive()
        k.opened()
        clock = 3_000L
        k.centralAttached()
        clock = 5_000L
        k.centralGone()

        assertEquals("immediately, not one interval later", 0L, k.delayUntilDue())
        assertTrue(k.tick())
        assertEquals("then back to the interval", 10_000L, k.delayUntilDue())
    }

    @Test
    fun aCentralLeavingAfterCloseSchedulesNothing() {
        // The ordinary end of a window: the listener's onCentralGone stops the peripheral, and only then is
        // the schedule read. A keepalive that armed here would advertise for a peripheral that is gone.
        val k = keepalive()
        k.opened()
        k.centralAttached()
        k.closed()
        k.centralGone()

        assertNull(k.delayUntilDue())
        clock = 100_000L
        assertFalse(k.tick())
    }

    @Test
    fun closingStopsTheReArmsAndReopeningStartsThemAgain() {
        val k = keepalive()
        k.opened()
        clock = 10_000L
        assertTrue(k.tick())

        k.closed()
        assertNull(k.delayUntilDue())
        clock = 30_000L
        assertFalse("a closed peripheral is not re-armed, however long it sits", k.tick())

        k.opened()
        assertEquals(10_000L, k.delayUntilDue())
        clock = 40_000L
        assertTrue(k.tick())
    }

    @Test
    fun theDelayIsFlooredAtZeroWhenATickIsOverdue() {
        val k = keepalive()
        k.opened()
        clock = 25_000L // two intervals late (a drive thread that was busy)
        assertEquals(0L, k.delayUntilDue())
        assertTrue(k.tick())
        assertEquals("the next one is an interval from NOW, not from the missed slot", 10_000L, k.delayUntilDue())
    }
}
