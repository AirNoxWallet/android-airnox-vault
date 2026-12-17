package app.airnox.vault.transport

/** The BLE peripheral's inbound bounds: one central at a time, a bounded inbound queue, and a bounded frame. BLE
 * has no backpressure of its own, and any central in range can connect. */
class BleInboundGate(
    private val maxInFlight: Int = 64,
    private val ratePerSecond: Int = 200,
    private val burst: Int = 64,
    private val churnLimit: Int = 128,
) {
    init {
        require(maxInFlight > 0) { "maxInFlight must be positive" }
        require(ratePerSecond > 0) { "ratePerSecond must be positive" }
        require(burst > 0) { "burst must be positive" }
        require(churnLimit > 0) { "churnLimit must be positive" }
    }

    enum class Admit { ACCEPT, REJECT_NO_SLOT, REJECT_QUEUE_FULL, REJECT_RATE }

    private var holder: String? = null
    private var consecutiveRejects = 0

    // Token bucket, refilled continuously from an injected monotonic clock (milliseconds).
    private var tokens = burst.toDouble()
    private var lastRefillMs = Long.MIN_VALUE

    /** True while a central holds the single connection slot. */
    @androidx.annotation.VisibleForTesting
    fun hasConnection(): Boolean = holder != null

    /** Grant the single connection slot to [central]. */
    fun connect(central: String, nowMs: Long): Boolean {
        val current = holder
        if (current != null && current != central) return false
        if (current == null) {
            holder = central
            consecutiveRejects = 0
            tokens = burst.toDouble()
            lastRefillMs = nowMs
        }
        return true
    }

    /** Release the slot if [central] holds it (a no-op otherwise, so a stray disconnect cannot evict a peer). */
    fun disconnect(central: String) {
        if (holder == central) {
            holder = null
            consecutiveRejects = 0
        }
    }

    /** Admit (or refuse) one RX write from [central] at [nowMs], given the transport's CURRENT inbound-queue depth
     * [inboundDepth] (read from the endpoint right before this call). On [Admit.ACCEPT] the caller delivers the
     * frame and a token is spent; every refusal increments the churn counter (see [shouldDisconnectCentral]). */
    fun admitWrite(central: String, inboundDepth: Int, nowMs: Long): Admit {
        if (holder != central) return reject(Admit.REJECT_NO_SLOT)
        if (inboundDepth >= maxInFlight) return reject(Admit.REJECT_QUEUE_FULL)
        refill(nowMs)
        if (tokens < 1.0) return reject(Admit.REJECT_RATE)
        tokens -= 1.0
        consecutiveRejects = 0
        return Admit.ACCEPT
    }

    /** True once the current central has been refused [churnLimit] times in a row — drop it. */
    fun shouldDisconnectCentral(): Boolean = consecutiveRejects >= churnLimit

    private fun reject(a: Admit): Admit {
        consecutiveRejects += 1
        return a
    }

    private fun refill(nowMs: Long) {
        if (lastRefillMs == Long.MIN_VALUE) {
            lastRefillMs = nowMs
            return
        }
        val elapsed = nowMs - lastRefillMs
        if (elapsed <= 0) return // a non-advancing or backward clock never mints tokens
        tokens = minOf(burst.toDouble(), tokens + elapsed * ratePerSecond / 1000.0)
        lastRefillMs = nowMs
    }
}
