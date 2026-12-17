package app.airnox.vault.device

import app.airnox.vault.transport.NativePeerStore

/** What a peers screen may do: read the roster, change what a peer may do, and forget it. Every operation uses the
 * full 32-byte static, never the display fingerprint, which can be collided. */
interface PeerDirectory {

    /** Every paired desktop, ascending by peer id. Throws [IllegalStateException] when the roster is not open: an
     * empty list would claim that no desktop is paired. */
    suspend fun pairedPeers(): List<NativePeerStore.Peer>

    /** Set what a peer may DO — its wallet ACL and pro tier — leaving WHO it is untouched. See
     * [DeviceCoordinator.setPeerBindings]: the read-modify-write happens inside the coordinator so the durable
     * replay floor is carried forward rather than trusted to a caller. */
    suspend fun setPeerBindings(
        connectedStatic: ByteArray,
        boundWallets: Set<String>,
        proAllowed: Boolean,
    ): Boolean

    /** FORGET a peer — the user-initiated revocation. Close that peer's session before calling, or the device
     * reports the desktop as forgotten while still answering it. */
    suspend fun forgetPeer(connectedStatic: ByteArray): Boolean
}
