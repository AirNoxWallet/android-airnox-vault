package app.airnox.vault.transport

/** The BLIND ROUTING HINT a desktop writes on the HINT characteristic once the link is up and before the
 * handshake. ROUTING, NEVER TRUST: public, outside the Noise transcript, never persisted, granting nothing. */
object RoutingHint {

    /** The blind hint on the wire. */
    const val BLIND_SIZE = 16

    /** Which of [desktops] wrote the blind [hint] to this phone ([phoneStatic]) under one of [buckets], the
     * scheduled buckets the connection was made under; null when none did, or when [hint] is not [BLIND_SIZE]
     * bytes. */
    fun blindIndex(hint: ByteArray, buckets: LongArray, phoneStatic: ByteArray, desktops: List<ByteArray>): Int? {
        if (hint.size != BLIND_SIZE || desktops.isEmpty()) return null
        return nativeResolveScheduled(hint, buckets, phoneStatic, desktops.toTypedArray()).takeIf { it >= 0 }
    }

    init {
        System.loadLibrary("airnox_vault")
    }

    @JvmStatic
    private external fun nativeResolveScheduled(
        hint: ByteArray,
        buckets: LongArray,
        phoneStatic: ByteArray,
        desktops: Array<ByteArray>,
    ): Int
}

/** What a card-free connection's blind routing hint is bound to: this phone's static and the scheduled bucket
 * whose uuid it advertised, the one the desktop found. */
class BlindHintKey(phoneStatic: ByteArray, private val bucket: Long) {
    private val phone = phoneStatic.copyOf()

    /** The index in [desktops] of the desktop that wrote [hint] under this key, or null. */
    fun index(hint: ByteArray, desktops: List<ByteArray>): Int? =
        RoutingHint.blindIndex(hint, longArrayOf(bucket), phone, desktops)
}
