package app.airnox.vault.device

import app.airnox.vault.transport.SapSession

/** What a verify-address screen may do on a live session: read what is held, say the user compared it, abandon it.
 * An acknowledgement names one address by its token, so it never answers a later one. */
interface VerifySeam {

    /** The receive address the desktop wants compared on this screen, or null when nothing is held. */
    fun pendingVerify(): SapSession.PendingVerify?

    /** The user has compared the address named by [token]. False means the token was stale and NOTHING was sent. */
    fun acknowledgeVerify(token: Long): Boolean

    /** Abandon whatever is held with a typed protocol error. False means nothing was sent. */
    fun abandonPendingVerify(reason: SapSession.FailReason): Boolean
}
