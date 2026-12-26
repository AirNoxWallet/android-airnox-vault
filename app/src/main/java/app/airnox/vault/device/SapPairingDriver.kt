package app.airnox.vault.device

import app.airnox.vault.crypto.SapFingerprint
import app.airnox.vault.journal.ActionJournals
import app.airnox.vault.journal.ActionRecords
import app.airnox.vault.journal.JournalSink
import app.airnox.vault.journal.recordQuietly
import app.airnox.vault.transport.BleFrameSink
import app.airnox.vault.transport.HostCardUri
import app.airnox.vault.transport.QrLink
import app.airnox.vault.transport.SapPairingSession

/** The handshake half of a pairing as a SHELL sees it — what [SapPairingDriver] exposes minus the transport seam. */
interface PairingHandshake {
    fun pump(): Int
    fun phase(): SapPairingSession.Phase
    fun sas(): String?
    fun failure(): SapPairingDriver.Outcome?
    suspend fun confirm(peerName: String): SapPairingDriver.Outcome
    fun reject(): SapPairingDriver.Outcome

    /** Re-drive the durable record after [confirm] threw on it with the endpoint spent; see [SapPairingDriver]. */
    suspend fun retryPersist(peerName: String): SapPairingDriver.Outcome

    /** The VERIFIED peer static, or null until the user has confirmed the SAS. [SapPairingDriver.Outcome.Paired]
     * carries only the display fingerprint, which is grindable and must never select a peer — so routing the
     * continuation through it would key the whole bootstrap on the one value the core says is display-only. */
    fun pinnedPeerStatic(): ByteArray?

    fun close()
}

/** Runs one pairing to a durable peer record with no rights. The code comparison is the only human check: nothing
 * persists before [confirm], [reject] persists nothing, and the name is the local user's, never the wire's. */
class SapPairingDriver private constructor(
    private val gate: PairingGate,
    private val session: SapPairingSession,
    private val transport: SapPairingSession.Transport,
    /** Whether the pairing is bound to the host card it was entered through: its SAS is then confirmed unasked. */
    val cardBound: Boolean = false,
    /** Where the pairing's end is recorded, once: paired once the record landed, refused when the person said the
     * codes differed or the endpoint caught an attacker or a desktop the card does not name. */
    private val journal: () -> JournalSink? = { ActionJournals.journal },
) : AutoCloseable, PairingHandshake {

    // Whether this pairing's end was recorded (or needs no entry): the shells read [failure] many times.
    private val ended = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Retired by [close] before the endpoint goes, whoever closes it (a lock on another thread, or the screen's
     * own end), so a QR screen that touches [qrLink] through it stands down instead of reaching the closed handle. */
    val fence = RetiredDriverFence()

    /** The animated-QR driver seam of the underlying session, for a QR transport to attach to. */
    fun qrLink(): QrLink = session

    /** The BLE driver's frame seam of the underlying session. A BLE peripheral moves frames through this while the
     * handshake runs through the driver; never also attach a QR driver to the same session. */
    fun bleSink(): BleFrameSink = object : BleFrameSink {
        override fun deliverInbound(frame: ByteArray) = session.deliverInbound(frame)
        override fun pump(): Int = session.pump()
        override fun takeOutbound(): ByteArray? = session.takeOutbound()
        override fun inboundDepth(): Int = session.inboundSize()
    }

    /** Whether the verified peer has already been durably recorded (guards [retryPersist]). */
    private var recorded = false

    // Set while the gate writes the verified peer: a [close] that lands then leaves the pairing's entry to that write.
    private val recording = java.util.concurrent.atomic.AtomicBoolean(false)

    // The gate's durable record of [verified], marked as under way for [close]; a write that throws is over.
    private suspend fun record(verified: ByteArray, peerName: String) {
        recording.set(true)
        try {
            gate.recordPairedPeer(verified, peerName, transport)
        } catch (t: Throwable) {
            recording.set(false)
            throw t
        }
    }

    /** How a pairing ended, for a shell to render. */
    sealed interface Outcome {
        /** The peer was verified and durably recorded, DEFAULT DENY. [peerId] is its display fingerprint. */
        data class Paired(val peerId: String) : Outcome

        /** The user reported that the two screens differed. Nothing was recorded. */
        data object RejectedByUser : Outcome

        /** An ACTIVE MITM was detected: the peer's revealed contribution did not open its commitment. This is NOT
         * the same as the user rejecting, and must not be reported as if it were — the protocol caught an attacker
         * on the wire. */
        data object MitmDetected : Outcome

        /** The handshake failed on a message the XX layer could not read. */
        data object Malformed : Outcome

        /** The desktop that answered is not the one whose card this phone scanned: its static is another. */
        data object CardMismatch : Outcome

        /** The call did not apply: the handshake is not at the SAS-compare step. */
        data object NotAtCompareStep : Outcome

        /** The endpoint did not reach PAIRED after the confirmation was applied: no wire failure, no user
         * decision, nothing recorded. */
        data object NotConfirmed : Outcome
    }

    /** Feed one link-received frame. */
    fun deliverInbound(frame: ByteArray) = session.deliverInbound(frame)

    /** Take the next frame to transmit, or null when none is queued. */
    fun takeOutbound(): ByteArray? = session.takeOutbound()

    /** Advance the handshake with everything that has arrived, draining to idle. */
    override fun pump(): Int = session.pump()

    /** The current handshake phase — the ONLY thing a shell may drive its step transitions off. */
    override fun phase(): SapPairingSession.Phase = session.phase()

    /** The short code to display for the user to compare against the peer's screen, or null until the handshake
     * reaches the compare step. */
    override fun sas(): String? = when (session.phase()) {
        SapPairingSession.Phase.AWAITING_USER_CONFIRM, SapPairingSession.Phase.PAIRED -> session.sas()
        else -> null
    }

    /** The user CONFIRMED the two screens matched: finishes the pairing and durably records the peer under
     * [peerName], DEFAULT DENY. If the persist FAILS it THROWS, never a success: a peer the desktop believes
     * paired but this device never recorded would fail every session with "not paired". */
    override suspend fun confirm(peerName: String): Outcome {
        if (session.phase() != SapPairingSession.Phase.AWAITING_USER_CONFIRM) {
            return Outcome.NotAtCompareStep
        }
        session.confirm()
        // Re-checked before anything is built: the endpoint is the only authority on whether the peer is verified, so
        // a confirm that did not reach PAIRED must never produce a record.
        if (session.phase() != SapPairingSession.Phase.PAIRED) {
            // Its own outcome, not outcomeOfFailure(): the endpoint did NOT fail, so error() is NONE, and flattening
            // that into Malformed would tell the user their peer sent an unreadable message when in truth this
            // device's own confirm did not take.
            return Outcome.NotConfirmed
        }
        // PAIRED-only: the session refuses to hand the static over otherwise, which IS the SAS gate.
        val verified = session.peerStatic()
        // session.confirm() has SPENT the endpoint: the gate's record is non-cancellable from its wait for the
        // roster on, so the pairing lands or throws here, never stops on a cancelled caller.
        // DEFAULT DENY is not passed here — the seam cannot express anything else. See PairingGate.
        record(verified, peerName)
        // The fingerprint comes from the copy already in hand — NOT a second trip into the session.
        recorded = true
        return paired(verified, peerName)
    }

    /** Re-drive the durable write after [confirm] threw on it — the ONE recoverable failure this driver has. The
     * handshake is done and the peer is verified; only the record did not land. */
    override suspend fun retryPersist(peerName: String): Outcome {
        if (recorded || session.phase() != SapPairingSession.Phase.PAIRED) return Outcome.NotAtCompareStep
        val verified = session.peerStatic()
        record(verified, peerName)
        recorded = true
        return paired(verified, peerName)
    }

    // The record landed: the pairing's one entry, then its outcome.
    private fun paired(verified: ByteArray, peerName: String): Outcome {
        val peerId = SapFingerprint.of(verified)
        if (ended.compareAndSet(false, true)) {
            recordQuietly(journal) { ActionRecords.paired(System.currentTimeMillis(), peerId, peerName, transport.code) }
        }
        return Outcome.Paired(peerId)
    }

    // A failed handshake's one entry: the person's refusal, or the phone's. Other failures are the link's, unrecorded.
    private fun endedWith(outcome: Outcome): Outcome {
        if (!ended.compareAndSet(false, true)) return outcome
        val byPhone = when (outcome) {
            Outcome.RejectedByUser -> false
            Outcome.MitmDetected, Outcome.CardMismatch -> true
            else -> return outcome
        }
        recordQuietly(journal) { ActionRecords.pairingRefused(System.currentTimeMillis(), byPhone, transport.code) }
        return outcome
    }

    /** The user reported that the two screens DIFFERED — abandon the pairing. Nothing is recorded, and the
     * verified static is never read. */
    override fun reject(): Outcome {
        if (session.phase() != SapPairingSession.Phase.AWAITING_USER_CONFIRM) return Outcome.NotAtCompareStep
        session.reject()
        // Read the reason back from the endpoint rather than asserting it: the endpoint is the authority on
        // why it failed, and going through the same bridge a MITM detection uses keeps that path live.
        return endedWith(outcomeOfFailure())
    }

    /** The verified peer static this pairing pinned, or null until the user has confirmed the code. Authorization
     * keys on this value, never on the display fingerprint. */
    override fun pinnedPeerStatic(): ByteArray? =
        if (session.phase() == SapPairingSession.Phase.PAIRED) session.peerStatic() else null

    /** The outcome of a handshake that failed on its own, without a user decision. Null unless it failed. */
    override fun failure(): Outcome? =
        if (session.phase() == SapPairingSession.Phase.FAILED) endedWith(outcomeOfFailure()) else null

    private fun outcomeOfFailure(): Outcome = when (session.error()) {
        SapPairingSession.Error.COMMITMENT_MISMATCH -> Outcome.MitmDetected
        SapPairingSession.Error.USER_REJECTED -> Outcome.RejectedByUser
        SapPairingSession.Error.MALFORMED -> Outcome.Malformed
        SapPairingSession.Error.CARD_MISMATCH -> Outcome.CardMismatch
        // A failed endpoint always names its reason. Reporting NONE as some specific cause would be the very
        // flattening the error bridge exists to prevent — fail loud instead of inventing a diagnosis.
        SapPairingSession.Error.NONE ->
            throw IllegalStateException("a failed pairing reported no error")
    }

    companion object {
        /** Open a pairing flow on this device's REAL persisted SAP identity, as the RESPONDER (the device always
         * answers; a desktop initiates). */
        suspend fun open(
            gate: PairingGate,
            appPassword: CharArray,
            transport: SapPairingSession.Transport,
            maxFramePayload: Int,
            maxMessageSize: Int,
            card: HostCardUri.HostCard? = null,
            journal: () -> JournalSink? = { ActionJournals.journal },
        ): SapPairingDriver {
            val session = gate.openPairingSession(appPassword, transport, maxFramePayload, maxMessageSize, card)
            return SapPairingDriver(gate, session, transport, cardBound = card != null, journal = journal)
        }
    }

    /** Releases the endpoint, zeroizing its Noise static, [fence] retired first. Idempotent. A flow abandoned
     * mid-handshake MUST be closed, or a later confirmation could land on a session the user has left. A confirm whose
     * record is being written keeps its journal entry. */
    override fun close() {
        fence.retire()
        if (!ended.get()) runCatching { failure() }
        if (!recording.get()) ended.set(true)
        session.close()
    }
}
