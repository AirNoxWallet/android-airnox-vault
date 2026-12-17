package app.airnox.vault.device

import app.airnox.vault.transport.SapSession

/** What a confirm screen may do on a session: read what is held, resolve it, and hear whether what it signed
 * reached the network. On a closed session the first three throw [IllegalStateException]. */
interface SigningSeam {

    /** What the peer is asking this device to sign, or null when nothing is pending. */
    fun pendingSignature(): SapSession.PendingSignature?

    /** The desktop's word that a signature this session produced reached the network, or null. It reports what was
     * heard before the link went, never a fresh fact. */
    fun broadcastReceipt(): SapSession.BroadcastReceipt?

    /** The token of the last held request the desktop withdrew, or 0, so the screen can say so instead of closing
     * without a word. It never throws, also on a closed session. */
    fun withdrawnToken(): Long

    /** Relay an explicit human APPROVAL for the request named by [token] — the only path by which we sign. */
    fun approve(token: Long): SapSession.ApproveOutcome

    /** Relay an explicit human REJECTION. False means the token was stale and NOTHING was sent. */
    fun reject(token: Long, reason: SapSession.RejectReason): Boolean

    /** Abandon whatever is held with a typed protocol error. The caller only decides whether it still owes its
     * transport a flush, so the two are equivalent to it. */
    fun abandonPending(reason: SapSession.FailReason): Boolean

    /** Answer the request named by [token] with a typed protocol error: nobody declined it, this device cannot
     * carry it. */
    fun abandon(token: Long, reason: SapSession.FailReason): Boolean =
        pendingSignature()?.takeIf { it.token == token }?.let { abandonPending(reason) } ?: false
}
