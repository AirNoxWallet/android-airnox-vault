package app.airnox.vault.transport

import androidx.annotation.VisibleForTesting

/** A frame-consuming SAP endpoint behind the BLE driver seam — the shape both [SapPairingSession] and [SapSession]
 * already expose (`deliverInbound` / `pump` / `takeOutbound`). The BLE peripheral owns none of the session
 * lifecycle or identity; it only moves whole layer-1 frames across this seam. */
interface BleFrameSink {
    /** Push one link-received layer-1 frame for the endpoint to consume on the next [pump]. */
    fun deliverInbound(frame: ByteArray)

    /** Advance the endpoint over every queued inbound frame; returns the number of messages consumed. */
    fun pump(): Int

    /** Take the next frame the endpoint wants to transmit, or null when its outbound queue is empty. */
    fun takeOutbound(): ByteArray?

    /** The transport's inbound queue depth, which [BleInboundGate] reads to refuse a write when the queue is
     * backed up. */
    fun inboundDepth(): Int
}

/** The TX side of the GATT profile: send one layer-1 frame as a notification on the TX characteristic. */
interface BleFrameNotifier {
    fun notifyFrame(frame: ByteArray): Boolean
}

/** How far a link's outbound has gone: [taken] frames taken from the endpoint, [sentThrough] of them reported sent
 * by the stack, in order, and [broken] once a completion reported a failure (nothing after it is counted sent). */
data class OutboundMark(val taken: Long, val sentThrough: Long, val broken: Boolean)

/** The pure frame-drive state machine of the BLE peripheral, the hardware-free half of `SapGattPeripheral`: the
 * GATT server calls it on each connection, RX write and notification-sent callback, and it drives the
 * [BleFrameSink] (deliver, pump, drain) and the [BleFrameNotifier] (one notification in flight). */
class BleFramePump(
    private val sink: BleFrameSink,
    private val notifier: BleFrameNotifier,
    private val gate: BleInboundGate,
) {
    private var notifyInFlight = false
    private val pending = ArrayDeque<ByteArray>() // taken from the sink, awaiting a free notify slot
    private var taken = 0L
    private var sentThrough = 0L
    private var broken = false

    /** A central connected: grant it the single slot. False if a DIFFERENT central already holds it. */
    fun onConnected(central: String, nowMs: Long): Boolean = gate.connect(central, nowMs)

    /** A central disconnected: release its slot and drop any un-sent outbound (it never rides a new link). */
    fun onDisconnected(central: String) {
        gate.disconnect(central)
        pending.clear()
        notifyInFlight = false
    }

    /** One RX-characteristic write from [central] at [nowMs]. After a refusal the caller should consult
     * [shouldDisconnectCentral] and drop a central that only ever floods. */
    fun onRxWrite(central: String, frame: ByteArray, nowMs: Long): BleInboundGate.Admit {
        val verdict = gate.admitWrite(central, sink.inboundDepth(), nowMs)
        if (verdict == BleInboundGate.Admit.ACCEPT) {
            sink.deliverInbound(frame)
            serviceOutbound()
        }
        return verdict
    }

    /** The stack signalled that the in-flight notification completed, [ok] when it reported success; free the slot
     * and drain the next. Only a completion while a notify is in flight counts a frame sent, and none after a
     * failed one. */
    fun onNotificationSent(ok: Boolean) {
        if (notifyInFlight) {
            if (!ok) broken = true else if (!broken) sentThrough++
        }
        notifyInFlight = false
        drain()
    }

    /** Pump the endpoint and move everything it now wants to send into the notify path. Safe to call at any time
     * (e.g. a periodic tick to retry a frame the stack refused for congestion while nothing was in flight); a
     * no-op when there is nothing to pump or send. */
    fun serviceOutbound(): OutboundMark {
        // The core contract is to drain fully on each readable signal — `while (pump() > 0)`, not one step,
        // which would be a silent partial drain. Draining also empties the transport's inbound queue, which is
        // the depth the gate reads.
        @Suppress("ControlFlowWithEmptyBody")
        while (sink.pump() > 0) {
        }
        while (true) {
            val f = sink.takeOutbound() ?: break
            pending.addLast(f)
            taken++
        }
        drain()
        return mark()
    }

    /** This link's outbound so far; a frame handed to the stack is not sent until its completion reports it. */
    fun mark(): OutboundMark = OutboundMark(taken, sentThrough, broken)

    /** True once the current central has been refused so many times in a row the caller should drop it. */
    fun shouldDisconnectCentral(): Boolean = gate.shouldDisconnectCentral()

    @VisibleForTesting
    fun pendingOutbound(): Int = pending.size

    @VisibleForTesting
    fun isNotifyInFlight(): Boolean = notifyInFlight

    private fun drain() {
        while (!notifyInFlight && pending.isNotEmpty()) {
            val f = pending.first()
            if (notifier.notifyFrame(f)) {
                pending.removeFirst()
                notifyInFlight = true
            } else {
                break // stack congested: keep the frame, retry on the next onNotificationSent / serviceOutbound
            }
        }
    }
}
