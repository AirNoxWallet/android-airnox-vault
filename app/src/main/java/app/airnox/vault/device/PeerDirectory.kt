package app.airnox.vault.device

import app.airnox.vault.transport.NativePeerStore

/** What a peers screen may do: read the roster, change what a peer may do, and forget it. Every operation uses the
 * full 32-byte static, never the display fingerprint, which can be collided. */
interface PeerDirectory {

    /** Every paired desktop, ascending by peer id. Throws [IllegalStateException] when the roster is not open: an
     * empty list would claim that no desktop is paired. */
    suspend fun pairedPeers(): List<NativePeerStore.Peer>

    /** Apply [change] to the peer's wallet grant as the roster holds it at the write, never as a screen last read it. A
     * wallet this device does not hold, or is deleting, is not added. Returns the grant as written, or null when the
     * peer is gone. */
    suspend fun changeGrant(connectedStatic: ByteArray, change: GrantChange): Set<String>?

    /** Set a peer's pro-tier consent, leaving its wallet grant as the roster holds it. False when the peer is gone. */
    suspend fun setProAllowed(connectedStatic: ByteArray, allowed: Boolean): Boolean

    /** FORGET a peer — the user-initiated revocation. Close that peer's session before calling, or the device
     * reports the desktop as forgotten while still answering it. */
    suspend fun forgetPeer(connectedStatic: ByteArray): Boolean
}
