package app.airnox.vault.device

/** The serialized SEAM onto the paired-desktop roster, as a session driver may touch it. */
interface PeerRoster {

    /** Durably advance the connected peer's replay floor. See [DeviceCoordinator.persistPeerCounter]. */
    suspend fun persistPeerCounter(connectedStatic: ByteArray, counter: ULong): Boolean

    /** Durably drop the connected peer — the revocation half. ⚠ Safe to call directly ONLY when the peer has no
     * live session, which the UNPAIR path guarantees (the endpoint tore itself down first). */
    suspend fun removePeer(connectedStatic: ByteArray): Boolean

    /** Stores the connected desktop's advertised name. A name the user typed is never replaced. Returns whether
     * anything was written; false is not an error. */
    suspend fun nameDesktop(connectedStatic: ByteArray, advertisedModel: String): Boolean

    /** Durably remove ONE wallet from the connected peer's grant, keeping the wallet — the write behind a
     * desktop's PEER_UNBIND_WALLET: the user removed that wallet on the desktop, so this phone clears its tick for
     * that desktop and for no other. */
    suspend fun unbindWallet(connectedStatic: ByteArray, walletId: String): Boolean
}
