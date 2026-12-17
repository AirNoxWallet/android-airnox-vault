package app.airnox.vault.device

import app.airnox.vault.transport.NativePeerStore

/** Whether a scanned host card's `pk` is a desktop this device has paired with. Compared by the full 32-byte
 * static, never by the display fingerprint, which can be collided. */
object HostResolution {

    /** The paired record whose static equals [hostStaticPub], or null — the unknown-host answer. */
    fun knownHost(peers: List<NativePeerStore.Peer>, hostStaticPub: ByteArray): NativePeerStore.Peer? =
        peers.firstOrNull { it.staticPub.contentEquals(hostStaticPub) }
}
