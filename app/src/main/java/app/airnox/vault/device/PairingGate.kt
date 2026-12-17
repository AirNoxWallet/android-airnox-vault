package app.airnox.vault.device

import app.airnox.vault.transport.HostCardUri
import app.airnox.vault.transport.SapPairingSession

/** What a pairing flow may do: open a pairing endpoint on the device's real identity, and durably record the peer
 * it verified. The sealed identity frame never appears here. */
interface PairingGate {

    /** Opens a pairing endpoint on the device's real identity. [card] is the host card the pairing came from;
     * bound, it stands for the code comparison. */
    suspend fun openPairingSession(
        appPassword: CharArray,
        transport: SapPairingSession.Transport,
        maxFramePayload: Int,
        maxMessageSize: Int,
        card: HostCardUri.HostCard? = null,
    ): SapPairingSession

    /** Durably records a verified peer with no rights. [staticPub] is the static the pairing verified. It takes
     * only what a pairing establishes, so a pairing flow cannot grant a wallet. */
    suspend fun recordPairedPeer(
        staticPub: ByteArray,
        name: String,
        transport: SapPairingSession.Transport,
    )
}
