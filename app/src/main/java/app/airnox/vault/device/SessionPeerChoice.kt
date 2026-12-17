package app.airnox.vault.device

import app.airnox.vault.transport.NativePeerStore

/** WHICH paired desktop a session is for. A named static not in the roster is [Unknown], never "the first one".
 * Never by the display fingerprint: `peer_id` is display and index only. */
sealed interface SessionPeerChoice {

    /** No desktop is paired: there is no static to pin a session to. */
    data object None : SessionPeerChoice

    /** Exactly one candidate — either the only paired desktop, or the one the caller named. */
    data class Single(val peer: NativePeerStore.Peer) : SessionPeerChoice

    /** Several paired desktops and nothing named one: the user picks. Ordered as the roster returned them. */
    data class Ambiguous(val peers: List<NativePeerStore.Peer>) : SessionPeerChoice

    /** A static was named that this device has no record of — fail closed, do not substitute another peer. */
    data object Unknown : SessionPeerChoice

    companion object {

        /** Resolve [peers] against an optionally [named] static (the user's pick, or later the host card's `pk`). */
        fun resolve(peers: List<NativePeerStore.Peer>, named: ByteArray? = null): SessionPeerChoice {
            if (peers.isEmpty()) return None
            if (named == null) {
                return if (peers.size == 1) Single(peers[0]) else Ambiguous(peers)
            }
            // A name that is not a whole static is not a name. Without this a zero-length `named` would match
            // a zero-length staticPub, and a truncated one would silently mean "I could not read the card".
            if (named.size != STATIC_SIZE) return Unknown
            val match = peers.firstOrNull { it.staticPub.contentEquals(named) }
            return if (match == null) Unknown else Single(match)
        }

        /** An X25519 static public key is 32 bytes. */
        const val STATIC_SIZE: Int = 32
    }
}
