package app.airnox.vault.transport

/** What this phone advertises when there is no card. Routing only: a wrong value costs one attempt. It decides
 * which UUID a time bucket maps to and when the advertisement may change. */
internal class ScheduledRendezvous(
    ownStaticPub: ByteArray,
    private val bucketOf: (unixSeconds: Long) -> Long = { RendezvousUuid.scheduledBucket(it) },
    private val uuidOf: (bucket: Long, phoneStaticPub: ByteArray) -> String = { b, s -> RendezvousUuid.scheduled(b, s) },
) {
    private val ownStaticPub: ByteArray = ownStaticPub.copyOf()

    init {
        require(this.ownStaticPub.size == RendezvousUuid.STATIC_SIZE) {
            "ownStaticPub: expected ${RendezvousUuid.STATIC_SIZE} bytes, got ${this.ownStaticPub.size}"
        }
    }

    /** The bucket [unixSeconds] falls in, by the shared arithmetic. */
    fun bucketAt(unixSeconds: Long): Long = bucketOf(unixSeconds)

    /** The uuid this phone advertises for [bucket]. */
    fun uuidFor(bucket: Long): String = uuidOf(bucket, ownStaticPub)

    /** Whether the advertisement should move from [advertisedBucket] to [nowBucket]: only when the bucket has
     * changed and the responder is idle, so a busy session is never cut. */
    fun shouldRoll(advertisedBucket: Long, nowBucket: Long, busy: Boolean): Boolean =
        nowBucket != advertisedBucket && !busy

    companion object {
        /** How often the screen re-reads the clock. Coarse on purpose: a roll a few seconds late is covered by
         *  the desktop's neighbour-bucket window; a tight loop buys nothing. */
        const val ROLL_POLL_MS: Long = 5_000L
    }
}
