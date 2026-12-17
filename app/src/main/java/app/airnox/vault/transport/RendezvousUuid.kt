package app.airnox.vault.transport

/** The derived rendezvous service UUID: BLAKE2b-256 over "SAP2-ble-rendezvous-v1", the card's token and the
 * phone's static, as a version-4 UUID. The native library computes it, so both ends produce the same string. */
object RendezvousUuid {
    /** The host card's `t` field. MUST stay `const`: [HostCardUri] aliases these sizes, and a `const val` is
     * INLINED by the compiler, so reading it never runs this object's `init` (the loadLibrary below). */
    const val TOKEN_SIZE = 16

    /** An X25519 static public. Same `const` rule as [TOKEN_SIZE]. */
    const val STATIC_SIZE = 32

    /** The shape a paired desktop resolves to THIS phone's record. */
    fun forPeer(token: ByteArray, phoneStaticPub: ByteArray): String {
        require(token.size == TOKEN_SIZE) { "token: expected $TOKEN_SIZE bytes, got ${token.size}" }
        require(phoneStaticPub.size == STATIC_SIZE) {
            "phoneStaticPub: expected $STATIC_SIZE bytes, got ${phoneStaticPub.size}"
        }
        return nativeForPeer(token, phoneStaticPub)
    }

    /** The "unknown host, pair me" shape — the derivation over 32 zero bytes. */
    fun unpaired(token: ByteArray): String {
        require(token.size == TOKEN_SIZE) { "token: expected $TOKEN_SIZE bytes, got ${token.size}" }
        return nativeUnpaired(token)
    }

    /** The service UUID for reconnecting without a card, derived from the current five-minute [bucket] and this
     * phone's static. Routing only, never trust: a wrong value fails closed. */
    fun scheduled(bucket: Long, phoneStaticPub: ByteArray): String {
        require(phoneStaticPub.size == STATIC_SIZE) {
            "phoneStaticPub: expected $STATIC_SIZE bytes, got ${phoneStaticPub.size}"
        }
        return nativeScheduled(bucket, phoneStaticPub)
    }

    /** The bucket [unixSeconds] falls in (five-minute steps). Through the bridge, not `/ 300` here: the ONE
     * arithmetic both ends run on their own clocks must have ONE source. */
    fun scheduledBucket(unixSeconds: Long): Long = nativeScheduledBucket(unixSeconds)

    private external fun nativeForPeer(token: ByteArray, phoneStaticPub: ByteArray): String
    private external fun nativeUnpaired(token: ByteArray): String
    private external fun nativeScheduled(bucket: Long, phoneStaticPub: ByteArray): String
    private external fun nativeScheduledBucket(unixSeconds: Long): Long

    init {
        System.loadLibrary("airnox_vault")
    }
}
