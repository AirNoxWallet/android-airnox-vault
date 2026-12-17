package app.airnox.vault.transport

/** The durable record of every paired desktop, in the native library: the pinned static, which is the
 * authorization key, the wallets it may use (none by default) and its replay floor. */
class NativePeerStore private constructor(@Volatile private var handle: Long) : AutoCloseable {

    /** One paired desktop, all public material. `boundWallets` are the wallets it may act on: none by default.
     * `lastSeen` comes from an untrusted clock and is for display only. */
    class Peer(
        val staticPub: ByteArray,
        val name: String,
        val boundWallets: Set<String>,
        val proAllowed: Boolean,
        val lastSeen: Long,
        val transport: SapPairingSession.Transport,
        val counter: ULong?,
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Peer) return false
            return staticPub.contentEquals(other.staticPub) && name == other.name &&
                boundWallets == other.boundWallets && proAllowed == other.proAllowed &&
                lastSeen == other.lastSeen && transport == other.transport && counter == other.counter
        }

        override fun hashCode(): Int {
            var result = staticPub.contentHashCode()
            result = 31 * result + name.hashCode()
            result = 31 * result + boundWallets.hashCode()
            result = 31 * result + proAllowed.hashCode()
            result = 31 * result + lastSeen.hashCode()
            result = 31 * result + transport.hashCode()
            result = 31 * result + (counter?.hashCode() ?: 0)
            return result
        }
    }

    /** The store document with [peer] inserted or replaced, without changing this store. A new pairing of a known
     * desktop drops whatever it had been granted. */
    fun documentWithPeerUpserted(peer: Peer): ByteArray {
        require(peer.staticPub.size == PEER_STATIC_SIZE) { "staticPub must be $PEER_STATIC_SIZE bytes" }
        // The counter crosses as the RAW BITS of its u64 (no range check — every bit pattern is a legal
        // floor); `hasCounter` carries the null/present distinction out of band.
        return nativeDocumentWithPeerUpserted(
            handle, peer.staticPub, peer.name.toByteArray(Charsets.UTF_8), peer.boundWallets.toTypedArray(),
            peer.proAllowed, peer.lastSeen, peer.transport.code, peer.counter != null,
            peer.counter?.toLong() ?: 0L,
        )
    }

    /** Every paired peer as a WHOLE record, ascending by peer_id — what a peers screen renders and what a
     * revocation or an ACL edit needs, since both key on [Peer.staticPub]. Read under ONE native lock, so the list
     * is a consistent snapshot rather than a stitched-together view that a concurrent write could tear. */
    fun peers(): List<Peer> = nativePeers(handle).toList()

    /** The canonical { version, peers: [...] } document (raw UTF-8 bytes) to seal + persist. */
    fun serialize(): ByteArray = nativeSerialize(handle)

    /** The store document with an advanced replay floor for [connectedStatic], without changing this store. Null
     * when the peer is gone, which a late write must never bring back, or its floor already covers the counter. */
    fun documentWithAdvancedCounter(connectedStatic: ByteArray, counter: ULong): ByteArray? {
        require(connectedStatic.size == PEER_STATIC_SIZE) { "connectedStatic must be $PEER_STATIC_SIZE bytes" }
        return nativeDocumentWithAdvancedCounter(handle, connectedStatic, counter.toLong()) // raw bits
    }

    /** The store document without the peer pinned by [connectedStatic]. The peer is found by its full static,
     * never by the fingerprint, which can be collided. */
    fun documentWithPeerRemoved(connectedStatic: ByteArray): ByteArray? {
        require(connectedStatic.size == PEER_STATIC_SIZE) { "connectedStatic must be $PEER_STATIC_SIZE bytes" }
        return nativeDocumentWithPeerRemoved(handle, connectedStatic)
    }

    /** This store's native handle, for the bindings that must use this same live store. Not public: a raw handle
     * never leaves the module. */
    internal fun nativeHandle(): Long = handle

    /** Release the native store. Idempotent. No secret to zeroize (a peer record is public material). */
    override fun close() {
        val h = handle
        handle = 0
        if (h != 0L) nativeClose(h)
    }

    companion object {
        /** The pinned SAP static size. */
        const val PEER_STATIC_SIZE = 32

        /** Builds a [Peer] from the native fields. [counterBits] are the raw bits of an unsigned 64-bit floor;
         * [hasCounter] tells a peer never contacted from one at floor 0. */
        @JvmStatic
        @JvmName("peerFromNative") // internal names are MANGLED in the JVM; JNI resolves by the literal name
        internal fun peerFromNative(
            staticPub: ByteArray,
            nameUtf8: ByteArray,
            boundWallets: Array<String>,
            proAllowed: Boolean,
            lastSeen: Long,
            transportCode: Int,
            hasCounter: Boolean,
            counterBits: Long,
        ): Peer {
            // Validate what is being CONSTRUCTED, not only what is written. A short static would build a
            // record that simply never contentEquals-matches, so a later grant or revocation would return a
            // silent "peer not found" instead of naming the real fault.
            require(staticPub.size == PEER_STATIC_SIZE) { "staticPub must be $PEER_STATIC_SIZE bytes" }
            return Peer(
                staticPub = staticPub,
                name = String(nameUtf8, Charsets.UTF_8),
                boundWallets = boundWallets.toSet(),
                proAllowed = proAllowed,
                lastSeen = lastSeen,
                transport = SapPairingSession.Transport.fromCode(transportCode),
                counter = if (hasCounter) counterBits.toULong() else null,
            )
        }

        init {
            System.loadLibrary("airnox_vault")
        }

        /** Opens a peer store from the decrypted [document], or an empty one for null. The document is parsed
         * strictly; a malformed one throws [IllegalArgumentException]. */
        fun open(document: ByteArray? = null): NativePeerStore = NativePeerStore(nativeOpen(document))

        @JvmStatic private external fun nativeOpen(document: ByteArray?): Long
        @JvmStatic private external fun nativeClose(handle: Long)
        @JvmStatic private external fun nativeDocumentWithPeerUpserted(
            handle: Long, staticPub: ByteArray, nameUtf8: ByteArray, boundWallets: Array<String>,
            proAllowed: Boolean, lastSeen: Long, transport: Int, hasCounter: Boolean, counter: Long,
        ): ByteArray
        @JvmStatic private external fun nativePeers(handle: Long): Array<Peer>
        @JvmStatic private external fun nativeSerialize(handle: Long): ByteArray
        @JvmStatic private external fun nativeDocumentWithPeerRemoved(
            handle: Long, connectedStatic: ByteArray,
        ): ByteArray?
        @JvmStatic private external fun nativeDocumentWithAdvancedCounter(
            handle: Long, connectedStatic: ByteArray, counter: Long,
        ): ByteArray?
    }
}
