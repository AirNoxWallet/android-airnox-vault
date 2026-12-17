package app.airnox.vault.transport

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The BLE peripheral's frame-drive state machine, off-device: delivery + the single-in-flight notify backpressure
 * + the gate integration, against fakes for the endpoint and the notify path. */
class BleFramePumpTest {

    /** A fake SAP endpoint: records what was delivered, models the transport inbound queue depth (deliver grows
     * it, [pumpDrains] pump clears it), and hands out queued outbound frames. */
    private class FakeSink : BleFrameSink {
        val delivered = mutableListOf<ByteArray>()
        val outbound = ArrayDeque<ByteArray>()
        private var queueDepth = 0
        var pumpDrains = true // whether pump() drains the inbound queue (a real pump always does)

        override fun deliverInbound(frame: ByteArray) { delivered.add(frame); queueDepth++ }
        override fun pump(): Int { if (pumpDrains) queueDepth = 0; return 0 }
        override fun takeOutbound(): ByteArray? = if (outbound.isEmpty()) null else outbound.removeFirst()
        override fun inboundDepth(): Int = queueDepth
    }

    /** A fake TX path: records notified frames; can be made to refuse (stack congestion). */
    private class FakeNotifier : BleFrameNotifier {
        val sent = mutableListOf<ByteArray>()
        var congested = false
        override fun notifyFrame(frame: ByteArray): Boolean {
            if (congested) return false
            sent.add(frame); return true
        }
    }

    private fun frame(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }

    @Test
    fun anAcceptedWriteIsDeliveredAndOneOutboundIsNotified() {
        val sink = FakeSink(); val notifier = FakeNotifier()
        val pump = BleFramePump(sink, notifier, BleInboundGate())
        assertTrue(pump.onConnected("A", nowMs = 0))
        sink.outbound.addLast(frame(9, 9)) // the endpoint will answer with one frame
        assertEquals(BleInboundGate.Admit.ACCEPT, pump.onRxWrite("A", frame(1, 2, 3), nowMs = 0))
        assertEquals(1, sink.delivered.size)
        assertArrayEquals(frame(1, 2, 3), sink.delivered[0])
        assertEquals(1, notifier.sent.size)
        assertArrayEquals(frame(9, 9), notifier.sent[0])
        assertTrue(pump.isNotifyInFlight())
    }

    @Test
    fun onlyOneNotificationIsInFlightUntilTheSentCallback() {
        val sink = FakeSink(); val notifier = FakeNotifier()
        val pump = BleFramePump(sink, notifier, BleInboundGate())
        pump.onConnected("A", 0)
        sink.outbound.addLast(frame(1)); sink.outbound.addLast(frame(2)); sink.outbound.addLast(frame(3))
        pump.onRxWrite("A", frame(0), nowMs = 0)
        assertEquals(1, notifier.sent.size)
        assertArrayEquals(frame(1), notifier.sent[0])
        assertEquals(2, pump.pendingOutbound())
        pump.onNotificationSent(true)
        assertEquals(2, notifier.sent.size); assertArrayEquals(frame(2), notifier.sent[1])
        assertEquals(1, pump.pendingOutbound())
        pump.onNotificationSent(true)
        assertEquals(3, notifier.sent.size); assertArrayEquals(frame(3), notifier.sent[2])
        assertEquals(0, pump.pendingOutbound())
        pump.onNotificationSent(true)
        assertFalse("nothing left in flight once drained", pump.isNotifyInFlight())
    }

    @Test
    fun aRejectedWriteIsNeitherDeliveredNorNotified() {
        val sink = FakeSink(); val notifier = FakeNotifier()
        val pump = BleFramePump(sink, notifier, BleInboundGate())
        pump.onConnected("A", 0)
        assertEquals(BleInboundGate.Admit.REJECT_NO_SLOT, pump.onRxWrite("B", frame(1), nowMs = 0))
        assertTrue(sink.delivered.isEmpty())
        assertTrue(notifier.sent.isEmpty())
    }

    @Test
    fun aCongestedStackHoldsTheFrameAndRetriesOnNextService() {
        val sink = FakeSink(); val notifier = FakeNotifier()
        val pump = BleFramePump(sink, notifier, BleInboundGate())
        pump.onConnected("A", 0)
        notifier.congested = true
        sink.outbound.addLast(frame(7))
        pump.onRxWrite("A", frame(0), nowMs = 0)
        assertTrue("nothing sent while congested", notifier.sent.isEmpty())
        assertEquals("frame retained", 1, pump.pendingOutbound())
        assertFalse(pump.isNotifyInFlight())
        notifier.congested = false
        pump.serviceOutbound()
        assertEquals(1, notifier.sent.size); assertArrayEquals(frame(7), notifier.sent[0])
        assertEquals(0, pump.pendingOutbound())
    }

    @Test
    fun disconnectDropsUnsentOutboundAndFreesTheSlot() {
        val sink = FakeSink(); val notifier = FakeNotifier()
        val pump = BleFramePump(sink, notifier, BleInboundGate())
        pump.onConnected("A", 0)
        notifier.congested = true
        sink.outbound.addLast(frame(1)); sink.outbound.addLast(frame(2))
        pump.onRxWrite("A", frame(0), nowMs = 0)
        assertEquals(2, pump.pendingOutbound())
        pump.onDisconnected("A")
        assertEquals("un-sent outbound is dropped, never rides a new link", 0, pump.pendingOutbound())
        assertFalse(pump.isNotifyInFlight())
        assertTrue(pump.onConnected("B", nowMs = 0))
    }

    @Test
    fun writesAreRefusedWhileTheInboundQueueIsBackedUp() {
        // maxInFlight 2, and a pump that does NOT drain (simulating the SAP stack falling behind): the third
        // un-drained write is refused, and a drain frees the queue so writes flow again.
        val gate = BleInboundGate(maxInFlight = 2, ratePerSecond = 1_000_000, burst = 1_000_000)
        val sink = FakeSink().apply { pumpDrains = false }
        val pump = BleFramePump(sink, FakeNotifier(), gate)
        pump.onConnected("A", 0)
        assertEquals(BleInboundGate.Admit.ACCEPT, pump.onRxWrite("A", frame(1), nowMs = 0)) // depth 0 -> 1
        assertEquals(BleInboundGate.Admit.ACCEPT, pump.onRxWrite("A", frame(2), nowMs = 0)) // depth 1 -> 2
        assertEquals(BleInboundGate.Admit.REJECT_QUEUE_FULL, pump.onRxWrite("A", frame(3), nowMs = 0)) // depth 2
        // The stack catches up: pump drains the queue, and the next write is admitted.
        sink.pumpDrains = true
        pump.serviceOutbound()
        assertEquals(BleInboundGate.Admit.ACCEPT, pump.onRxWrite("A", frame(4), nowMs = 0))
    }

    @Test
    fun theMarkCountsEveryFrameTakenAndOnlyCompletionsInFlight() {
        val sink = FakeSink(); val notifier = FakeNotifier()
        val pump = BleFramePump(sink, notifier, BleInboundGate())
        pump.onConnected("A", 0)
        sink.outbound.addLast(frame(1)); sink.outbound.addLast(frame(2)); sink.outbound.addLast(frame(3))
        pump.onRxWrite("A", frame(0), nowMs = 0)
        assertEquals("three taken, one handed to the stack, none reported sent", OutboundMark(3, 0, false), pump.mark())
        pump.onNotificationSent(true)
        assertEquals(OutboundMark(3, 1, false), pump.mark())
        pump.onNotificationSent(true)
        pump.onNotificationSent(true)
        assertEquals(OutboundMark(3, 3, false), pump.mark())
        // A completion with nothing in flight reports no frame: it cannot vouch for one still to be sent.
        pump.onNotificationSent(true)
        sink.outbound.addLast(frame(4))
        assertEquals(OutboundMark(4, 3, false), pump.serviceOutbound())
    }

    @Test
    fun aFailedCompletionBreaksTheCountForGood() {
        val sink = FakeSink(); val notifier = FakeNotifier()
        val pump = BleFramePump(sink, notifier, BleInboundGate())
        pump.onConnected("A", 0)
        sink.outbound.addLast(frame(1)); sink.outbound.addLast(frame(2))
        pump.onRxWrite("A", frame(0), nowMs = 0)
        pump.onNotificationSent(false)
        assertEquals("the failed frame is not counted sent", OutboundMark(2, 0, true), pump.mark())
        assertEquals("the slot is still freed for the next frame", 2, notifier.sent.size)
        pump.onNotificationSent(true)
        assertEquals("a later success cannot vouch for the frame that failed", OutboundMark(2, 0, true), pump.mark())
    }

    @Test
    fun aRefusedNotifyLeavesTheMarkAhead() {
        val sink = FakeSink(); val notifier = FakeNotifier()
        val pump = BleFramePump(sink, notifier, BleInboundGate())
        pump.onConnected("A", 0)
        notifier.congested = true
        sink.outbound.addLast(frame(7))
        assertEquals("taken from the endpoint but refused by the stack", OutboundMark(1, 0, false), pump.serviceOutbound())
        notifier.congested = false
        assertEquals("handed to the stack is not sent", OutboundMark(1, 0, false), pump.serviceOutbound())
        pump.onNotificationSent(true)
        assertEquals(OutboundMark(1, 1, false), pump.mark())
    }
}
