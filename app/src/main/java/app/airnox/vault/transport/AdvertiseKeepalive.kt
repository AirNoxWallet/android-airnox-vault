package app.airnox.vault.transport

/** Keeps a connectable advertisement on the air while the peripheral is open and unoccupied. Android stops it
 * without a word when a central connects, so it is re-armed when the central leaves and on every interval. */
class AdvertiseKeepalive(
    private val intervalMs: Long,
    private val now: () -> Long,
) {
    init {
        require(intervalMs > 0) { "the keepalive interval must be positive" }
    }

    // `dueAt` IS the state: null means nothing is due — because a central is being served, or because the peripheral
    // is closed — and a time means the advertisement is owed then.
    private var open = false
    private var dueAt: Long? = null

    /** The peripheral opened and its first advertisement is on the air: the next re-arm is one interval out. */
    fun opened() {
        open = true
        dueAt = now() + intervalMs
    }

    /** A central is being served. Its connection ALREADY consumed the advertisement, and a second central would be
     * refused anyway ([SapGattPeripheral] serves one), so re-arming here would put the peripheral back on the air
     * for a caller it cannot accept: nothing is due until this one leaves. */
    fun centralAttached() {
        dueAt = null
    }

    /** The central went away: the slot is free, so the advertisement is due back IMMEDIATELY, not in an interval. */
    fun centralGone() {
        dueAt = if (open) now() else null
    }

    /** The peripheral closed: nothing is due again until a fresh [opened]. */
    fun closed() {
        open = false
        dueAt = null
    }

    /** Milliseconds until the next re-arm, floored at zero; null when none is due (closed, or occupied). */
    fun delayUntilDue(): Long? {
        val due = dueAt ?: return null
        return (due - now()).coerceAtLeast(0L)
    }

    /** Answer a tick: true when the caller must re-arm the advertisement NOW, and the next one is scheduled an
     * interval out. */
    fun tick(): Boolean {
        val due = dueAt ?: return false
        if (now() < due) {
            return false
        }
        dueAt = now() + intervalMs
        return true
    }
}
