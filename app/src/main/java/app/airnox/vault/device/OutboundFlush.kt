package app.airnox.vault.device

/** How the active transport sends what a session has already sealed. Never under the manager's mutex, because a
 * flush calls back into it, and never on the main looper, because it blocks. */
fun interface OutboundFlush {

    /** Why the manager ends the session this flush served: a device lock, or the person unpairing its desktop. */
    enum class Cause { LOCK, UNPAIR }

    /** Pushes what the driver has sealed. Returns whether a transport drove it. It must not throw: it runs on the
     * way down from a lock, and an exception would leave the endpoint and its identity open. */
    suspend fun flush(): Boolean

    /** The manager is about to close the driver this flush served, for [cause]. It must not throw and must not
     * block. */
    fun retire(cause: Cause) {}
}
