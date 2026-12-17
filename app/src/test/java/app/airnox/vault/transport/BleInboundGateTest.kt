package app.airnox.vault.transport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The BLE inbound admission bounds. Each attack the gate exists to blunt is a case here: a second central, a
 * write flood outrunning the pump (the transport inbound queue backs up), a rate flood, and a central that only
 * ever floods. */
class BleInboundGateTest {

    @Test
    fun constructionRejectsNonPositiveBounds() {
        assertThrows(IllegalArgumentException::class.java) { BleInboundGate(maxInFlight = 0) }
        assertThrows(IllegalArgumentException::class.java) { BleInboundGate(ratePerSecond = 0) }
        assertThrows(IllegalArgumentException::class.java) { BleInboundGate(burst = 0) }
        assertThrows(IllegalArgumentException::class.java) { BleInboundGate(churnLimit = 0) }
    }

    @Test
    fun onlyOneCentralHoldsTheSlot() {
        val g = BleInboundGate()
        assertFalse(g.hasConnection())
        assertTrue(g.connect("A", nowMs = 0))
        assertTrue(g.hasConnection())
        assertFalse("a second central is refused", g.connect("B", nowMs = 0))
        assertTrue("the same central re-connecting is idempotent", g.connect("A", nowMs = 0))
        assertEquals(BleInboundGate.Admit.REJECT_NO_SLOT, g.admitWrite("B", inboundDepth = 0, nowMs = 0))
        g.disconnect("A")
        assertFalse(g.hasConnection())
        assertTrue(g.connect("B", nowMs = 0))
    }

    @Test
    fun aStrayDisconnectFromANonHolderDoesNotEvict() {
        val g = BleInboundGate()
        assertTrue(g.connect("A", nowMs = 0))
        g.disconnect("B") // not the holder
        assertTrue("A still holds the slot", g.hasConnection())
        assertEquals(BleInboundGate.Admit.ACCEPT, g.admitWrite("A", inboundDepth = 0, nowMs = 0))
    }

    @Test
    fun theQueueBoundRefusesWhenTheInboundDepthReachesTheCap() {
        // Big rate/burst so ONLY the queue depth is under test. maxInFlight = 4.
        val g = BleInboundGate(maxInFlight = 4, ratePerSecond = 1_000_000, burst = 1_000_000)
        g.connect("A", nowMs = 0)
        // Below the cap: admitted.
        assertEquals(BleInboundGate.Admit.ACCEPT, g.admitWrite("A", inboundDepth = 0, nowMs = 0))
        assertEquals(BleInboundGate.Admit.ACCEPT, g.admitWrite("A", inboundDepth = 3, nowMs = 0))
        // At or above the cap (the pump has fallen behind): refused, no matter the rate.
        assertEquals(BleInboundGate.Admit.REJECT_QUEUE_FULL, g.admitWrite("A", inboundDepth = 4, nowMs = 0))
        assertEquals(BleInboundGate.Admit.REJECT_QUEUE_FULL, g.admitWrite("A", inboundDepth = 9, nowMs = 0))
        // Once the queue drains back below the cap, writes flow again.
        assertEquals(BleInboundGate.Admit.ACCEPT, g.admitWrite("A", inboundDepth = 1, nowMs = 0))
    }

    @Test
    fun theRateLimitRefusesABurstThenRefillsOverTime() {
        val g = BleInboundGate(maxInFlight = 1_000_000, ratePerSecond = 100, burst = 8)
        g.connect("A", nowMs = 0)
        repeat(8) { assertEquals(BleInboundGate.Admit.ACCEPT, g.admitWrite("A", inboundDepth = 0, nowMs = 0)) }
        assertEquals("the 9th write in the same instant exhausts the bucket", BleInboundGate.Admit.REJECT_RATE, g.admitWrite("A", 0, 0))
        // 100/s => 10 ms per token. After 50 ms, 5 tokens are back.
        var accepted = 0
        for (i in 0 until 5) {
            if (g.admitWrite("A", inboundDepth = 0, nowMs = 50) == BleInboundGate.Admit.ACCEPT) accepted++
        }
        assertEquals(5, accepted)
        assertEquals(BleInboundGate.Admit.REJECT_RATE, g.admitWrite("A", inboundDepth = 0, nowMs = 50))
        // The bucket never exceeds its burst capacity, however long the link idles.
        var run = 0
        while (g.admitWrite("A", inboundDepth = 0, nowMs = 10_000_000) == BleInboundGate.Admit.ACCEPT) run++
        assertEquals("capacity is capped at burst", 8, run)
    }

    @Test
    fun aBackwardClockMintsNoTokens() {
        val g = BleInboundGate(maxInFlight = 1_000_000, ratePerSecond = 100, burst = 2)
        g.connect("A", nowMs = 1_000)
        assertEquals(BleInboundGate.Admit.ACCEPT, g.admitWrite("A", inboundDepth = 0, nowMs = 1_000))
        assertEquals(BleInboundGate.Admit.ACCEPT, g.admitWrite("A", inboundDepth = 0, nowMs = 1_000))
        assertEquals(BleInboundGate.Admit.REJECT_RATE, g.admitWrite("A", inboundDepth = 0, nowMs = 1_000))
        // A clock that goes backward must not refill the bucket.
        assertEquals(BleInboundGate.Admit.REJECT_RATE, g.admitWrite("A", inboundDepth = 0, nowMs = 0))
    }

    @Test
    fun repeatedRefusalsRaiseTheDisconnectSignalAndAcceptsResetIt() {
        val g = BleInboundGate(maxInFlight = 1, ratePerSecond = 1_000_000, burst = 1_000_000, churnLimit = 3)
        g.connect("A", nowMs = 0)
        assertEquals(BleInboundGate.Admit.ACCEPT, g.admitWrite("A", inboundDepth = 0, nowMs = 0))
        assertFalse(g.shouldDisconnectCentral())
        // The queue is backed up (depth 1 >= cap 1): three refusals in a row.
        repeat(2) { assertEquals(BleInboundGate.Admit.REJECT_QUEUE_FULL, g.admitWrite("A", inboundDepth = 1, nowMs = 0)) }
        assertFalse("2 < churnLimit 3", g.shouldDisconnectCentral())
        assertEquals(BleInboundGate.Admit.REJECT_QUEUE_FULL, g.admitWrite("A", inboundDepth = 1, nowMs = 0))
        assertTrue("3 consecutive rejects trips it", g.shouldDisconnectCentral())
        // A single accepted write (the queue drained) resets the streak.
        assertEquals(BleInboundGate.Admit.ACCEPT, g.admitWrite("A", inboundDepth = 0, nowMs = 0))
        assertFalse(g.shouldDisconnectCentral())
    }

    @Test
    fun reconnectResetsPerConnectionState() {
        val g = BleInboundGate(maxInFlight = 1, ratePerSecond = 1_000_000, burst = 1_000_000, churnLimit = 2)
        g.connect("A", nowMs = 0)
        repeat(2) { g.admitWrite("A", inboundDepth = 1, nowMs = 0) } // two rejects -> trips churn
        assertTrue(g.shouldDisconnectCentral())
        g.disconnect("A")
        assertTrue(g.connect("B", nowMs = 0))
        assertFalse("fresh connection: churn cleared", g.shouldDisconnectCentral())
    }
}
