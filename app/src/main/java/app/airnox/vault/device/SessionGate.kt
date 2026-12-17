package app.airnox.vault.device

import app.airnox.vault.transport.SapSession

/** What opens an operational session on the device's real identity, as [PairingGate] does for a pairing. One
 * implementation, [DeviceCoordinatorHolder], serializes them all. */
interface SessionGate {

    /** Opens an operational session for the peer pinned by [connectedStatic]. An implementation must read identity
     * and roster under one hold, and must not lose an opened session to cancellation, which would leak the
     * unsealed static. */
    suspend fun openSession(
        appPassword: CharArray,
        connectedStatic: ByteArray,
        transport: SapSession.Transport,
        schemaMin: Int,
        schemaMax: Int,
        maxFramePayload: Int,
        maxMessageSize: Int,
    ): SapSession
}

/** The three DRIVER-FACING seams as ONE implementable surface — what a transport needs, and what
 * [DeviceCoordinatorHolder] provides. [PeerDirectory] is deliberately NOT part of it: it is the user's seam, and a
 * driver that could be handed a [DeviceGate] must not thereby be able to widen its own ACL. */
interface DeviceGate : PeerRoster, SessionGate, PairingGate
