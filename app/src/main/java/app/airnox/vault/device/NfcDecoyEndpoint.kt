package app.airnox.vault.device

import app.airnox.vault.transport.SapSession

/** The endpoint an NFC link gets when its OPEN names no desktop here and no armed pairing: a decoy that answers as
 * a real session does. It holds no slot and no identity. Drive thread only. */
internal class NfcDecoyEndpoint(private val session: SapSession) : NfcEndpoint {
    override fun deliverInbound(frame: ByteArray) = session.deliverInbound(frame)

    override fun pump(): Int = session.pump()

    override fun takeOutbound(): ByteArray? = session.takeOutbound()

    override fun refuseHeld(): Boolean = false

    override fun isSpent(): Boolean = session.phase().isTerminal()

    override fun refusedPairing(): Boolean = session.handshakeRefused()

    override fun release() = session.close()
}
