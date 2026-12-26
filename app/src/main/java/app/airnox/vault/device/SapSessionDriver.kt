package app.airnox.vault.device

import app.airnox.vault.transport.QrLink
import app.airnox.vault.transport.SapSession
import app.airnox.vault.ui.session.SessionJournal

/** Drives one live session and does the persistence its endpoint cannot: it drains the transport, drops the peer
 * on UNPAIR, and advances the replay floor. It never decides to sign: [approve] and [reject] relay a human
 * decision. Not thread-safe. */
class SapSessionDriver internal constructor(
    private val session: SapSession,
    connectedStatic: ByteArray,
    private val roster: PeerRoster,
    /** This session's journal hooks, naming the desktop it serves; its screens and the lock path write through it. */
    val journal: SessionJournal,
    // The link the session runs over: it decides whether a finished sync is cued ([SyncEndCue]).
    transport: SapSession.Transport,
) : AutoCloseable, SigningSeam, VerifySeam {

    /** The peer this session authenticated, copied so a caller cannot mutate the key both roster writes
     *  resolve by. Resolution is ALWAYS by the full static, never by the grindable peer_id fingerprint. */
    private val connectedStatic: ByteArray = connectedStatic.copyOf()

    /** Latches the UNPAIR drop so repeated pumps in the terminal phase do not re-attempt it. */
    private var peerRemoved = false

    /** Latches the item-D name stamp: one roster ask per session once the desktop's caps landed. */
    private var nameStamped = false

    /** The session's "sync finished" cue, fired at most once, and never on NFC. */
    private val syncEnd = SyncEndCue(transport)

    /** Whether this session has cued a finished sync ([SyncEndCue]); never on NFC. A plain read, safe after close. */
    internal val syncCued: Boolean get() = syncEnd.fired

    /** Unbinds the desktop asked for (PEER_UNBIND_WALLET) whose durable write has not landed yet, in order. */
    private val unbindsToWrite = LinkedHashSet<String>()

    init {
        LockedWalletAsks.beginSession()
    }

    /** The current session phase. */
    fun phase(): SapSession.Phase = session.phase()

    /** Whether the setup failed in its KK handshake ([SapSession.handshakeRefused]). */
    fun handshakeRefused(): Boolean = session.handshakeRefused()

    /** The static of the peer this session serves, as hex, so a busy refusal can name it. Display and routing
     * only, never an authorization input. */
    fun peerStaticHex(): String = StaticHex.encode(connectedStatic)

    /** The animated-QR driver seam of the underlying session, for a QR transport to attach to. */
    fun qrLink(): QrLink = session

    /** Drains every queued message, seals what is owed, then persists. A failed roster write throws and must not
     * be treated as a plain teardown: a lost revocation would leave a peer paired. An abandoned session leaves the
     * removal owed to the roster's holder, which refuses that peer and tries the write again. */
    suspend fun pump(): Int {
        // Drive this through [SapSessionManager.pump] in production: the manager serializes it against
        // teardown, and a pump racing a close would otherwise persist onto a roster that is being dropped.
        var total = 0
        while (true) {
            val consumed = session.pump()
            if (consumed == 0) break
            total += consumed
        }

        if (session.phase() == SapSession.Phase.UNPAIRED) {
            // The peer revoked the pairing and the endpoint already tore the session down. Drop its record
            // durably, exactly once, and persist NO counter — the record it would advance is gone.
            if (!peerRemoved) {
                roster.removePeer(connectedStatic)
                peerRemoved = true
            }
            return total
        }

        // A CLOSED session still persists: SESSION_CLOSE ends the session but KEEPS the pairing, so its
        // replay floor must survive for the peer's next one.
        session.persistedRequestCounter()?.let { roster.persistPeerCounter(connectedStatic, it) }

        // PEER_UNBIND_WALLET: the desktop asked this phone to stop sharing a wallet with it; the handler recorded the
        // wi: and answered, and the durable write is this driver's, because the roster must not be taken inside a
        // handler.
        LockedWalletAsks.note(session.drainLockedAsks())
        syncEnd.afterPump(session::servedAddressBookRead)

        unbindsToWrite.addAll(session.drainUnbinds())
        val pendingUnbinds = unbindsToWrite.iterator()
        while (pendingUnbinds.hasNext()) {
            val walletId = pendingUnbinds.next()
            try {
                roster.unbindWallet(connectedStatic, walletId)
                pendingUnbinds.remove()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Throwable) {
                break // the roster refused; the next pump asks again
            }
        }

        // Once the desktop's name has arrived, writes it into the roster, after the replay floor. A failure here is
        // contained and retried, never ending the session.
        if (!nameStamped) {
            val model = session.peerDeviceInfo()?.model
            if (!model.isNullOrBlank()) {
                try {
                    if (roster.nameDesktop(connectedStatic, model)) journal.party?.peerName = model
                    nameStamped = true
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    // Retried by the next pump; the session is worth more than the label.
                }
            }
        }
        return total
    }

    /** What the peer is asking this device to sign, or null when nothing is pending. See
     *  [SapSession.pendingSignature] — every field is device-verified and safe to render as fact. */
    override fun pendingSignature(): SapSession.PendingSignature? = session.pendingSignature()

    /** The desktop's word that the signature this session produced reached the network, or null. TOTAL, unlike the
     * other reads: the outcome screen outlives the link, so this is called on a closed session too and must answer
     * rather than throw. */
    override fun broadcastReceipt(): SapSession.BroadcastReceipt? =
        runCatching { session.receiptForOurSignature() }.getOrNull()

    /** The token of the last held request the desktop withdrew, or 0. It never throws. */
    override fun withdrawnToken(): Long = runCatching { session.withdrawnToken() }.getOrDefault(0L)

    /** Relay an explicit human APPROVAL for the request named by [token]. This is the only path by which this
     * device signs for a peer. What still guards the signature is device-side and unchanged — the strict URN
     * parse, the urn.wi == request.wi check, the family cross-check, the EVM chain-binding, and the peer's ACL. */
    override fun approve(token: Long): SapSession.ApproveOutcome = session.approveSignature(token)

    /** Relay an explicit human REJECTION. Returns false if the token is stale, meaning nothing was sent. */
    override fun reject(token: Long, reason: SapSession.RejectReason): Boolean =
        session.rejectSignature(token, reason)

    /** Abandon the pending request with a typed protocol error — the transient exit, when nobody decided against
     * signing but this device cannot carry it through. */
    override fun abandon(token: Long, reason: SapSession.FailReason): Boolean =
        session.failPendingSignature(token, reason)

    /** A frame to transmit over the link, or null when none is queued. The transport driver pulls these. */
    fun takeOutbound(): ByteArray? = session.takeOutbound()

    /** Hand the session one frame received over the link. It is consumed by the next [pump]. */
    fun deliverInbound(frame: ByteArray) = session.deliverInbound(frame)

    /** The transport's inbound queue depth: frames delivered but not yet consumed. */
    fun inboundSize(): Int = session.inboundSize()

    /** Abandons a HELD signing request on a session that STAYS UP (the app locked, a policy withdrew it),
     * answering the peer with a typed protocol error; returns whether anything was abandoned. The reply is only
     * sealed, so the transport must still flush it, which is why this is separate from [close]. */
    override fun abandonPending(reason: SapSession.FailReason): Boolean =
        session.pendingSignature()?.let { session.failPendingSignature(it.token, reason) } ?: false

    // ── the VERIFY_ADDR seam ([VerifySeam]) — the derivation held for this screen ──────────────────────

    /** The receive address the desktop wants compared here, or null. See [SapSession.pendingVerify]. */
    override fun pendingVerify(): SapSession.PendingVerify? = session.pendingVerify()

    /** The user has compared the address named by [token]: the derivation goes back. False = stale, nothing sent. */
    override fun acknowledgeVerify(token: Long): Boolean = session.acknowledgeVerify(token)

    /** Abandon a HELD verification on a session that stays up (the screen is going away without the user's look) —
     * the same policy sweep as [abandonPending], for the same reason: held, it would leave the desktop waiting and
     * every later verification answering ERROR(busy). */
    override fun abandonPendingVerify(reason: SapSession.FailReason): Boolean =
        session.pendingVerify()?.let { session.failPendingVerify(it.token, reason) } ?: false

    /** SAY GOODBYE: seals an authenticated SESSION_CLOSE into the outbound queue for the caller to flush; false
     * when there is nothing to say (a session that is not Operational owes no goodbye). Only SEALED: the caller
     * flushes it through the frame pump, as an abandon, and then closes. */
    fun sealGoodbye(): Boolean = session.closeSession()

    /** Ends this session locally, releasing the native endpoint and zeroizing its keys. A caller that wants the
     * peer told calls [abandonPending] (a held request) and [sealGoodbye] (SESSION_CLOSE) first, flushes the
     * outbound frames over its transport, and only then closes. */
    override fun close() {
        session.close()
    }
}
