package app.airnox.vault.ui.session

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.airnox.vault.R
import app.airnox.vault.device.SigningSeam
import app.airnox.vault.diag.LogcatSteps
import app.airnox.vault.diag.StepLog
import app.airnox.vault.journal.DurableResult
import app.airnox.vault.journal.JournalOutcome
import app.airnox.vault.text.UiMessage
import app.airnox.vault.transport.SapSession
import app.airnox.vault.ui.notify.AttentionCues
import java.util.concurrent.atomic.AtomicLong

/** The human decision over a held signing request, shared by every transport. It never decides: [approve] comes
 * only from a human action, and the only deadline is the screen's. */
class DeviceConfirmState(
    private val seam: SigningSeam,
    private val journal: SessionJournal,
    private val log: StepLog = LogcatSteps(TAG),
    // Raised once per held request's token (and once for an unreadable one), on the refreshing thread; must not block.
    private val onArrived: () -> Unit = AttentionCues::signRequestArrived,
) {

    /** What the seam holds, projected for display, or null when nothing is pending. */
    var request by mutableStateOf<DeviceSignRequest?>(null)
        private set

    /** Set when the seam could not be READ — the session is gone, or it holds something this build cannot render.
     * Non-null means the screen must appear in its fault form, offering only "tell the desktop and give up"
     * ([abandon]), because there is no token to decide with. */
    var fault by mutableStateOf<UiMessage?>(null)
        private set

    /** The outcome of the LAST decision this state relayed; null until one is made. */
    var decision by mutableStateOf<Decision?>(null)
        private set

    /** The desktop's word that the signature reached the network, or null. It only stands beside a
     * [Decision.SIGNED]. */
    var sent by mutableStateOf<SapSession.BroadcastReceipt?>(null)
        private set

    /** Whether the transport carried the last [decision]'s answer off this device: true when the flush after it
     * reported the answer sent, false when it did not, null until the flush has answered. Cleared with the
     * decision ([recordDecision]), so one decision's delivery never stands under the next. */
    var delivered by mutableStateOf<Boolean?>(null)
        private set

    /** The request the last [decision] was about, so its notice can name what was decided; null with no decision,
     * and cleared with it ([recordDecision]), so one request is never named under another's outcome. */
    var decided by mutableStateOf<DeviceSignRequest?>(null)
        private set

    /** Why the journal refused the last approval ([Decision.JOURNAL_REFUSED]); null for any other decision. */
    var refusal by mutableStateOf<DurableResult.Cause?>(null)
        private set

    // The token whose approval is under way (its entry being written), 0 for none: the first approve() of a token
    // claims it, so a second call for it does nothing, and a decline of it waits it out.
    private val approving = AtomicLong(0L)

    // The token the person was last cued for; null for none. Read and written by refresh() only.
    private var lastCuedToken: Long? = null

    // An unreadable request was cued and no token has been read since: the first one read is taken as that request's.
    private var cuedUnread = false

    // The journal seq of the approval behind a SIGNED decision, so its broadcast receipt names it.
    @Volatile
    private var approvalSeq: Long? = null

    /** Whether the confirm screen must be on top: something is held, or something is wrong with what is held. */
    val needsUser: Boolean get() = request != null || fault != null

    /** How the seam answered a relayed decision. */
    enum class Decision {
        /** A real signature was produced and its response sealed for transmission. */
        SIGNED,

        /** A SIGN_REJECT was sealed — the peer is told, explicitly, that a human said no. */
        REJECTED,

        /** The screen's own window ran out: nothing was signed, and the peer is told nobody answered in time,
         * never that a person said no. */
        TIMED_OUT,

        /** The key port could not sign (the wallet is locked or gone); a protocol ERROR went out instead. */
        SIGN_FAILED,

        /** The request was already gone when the decision landed. The peer received NOTHING for it. */
        LATE,

        /** The desktop withdrew the request before anyone here answered it. Nothing was signed, and nothing has to
         * be sent back. */
        WITHDRAWN,

        /** The session itself is closed — the link dropped under the confirm screen. Nothing was sent. */
        SESSION_GONE,

        /** The seam refused the decision in a way this build does not understand — a core that grew an outcome
         * this version has no name for, or a token it never issued. Nothing was signed by us either way. */
        DEVICE_FAULT,

        /** The journal could not record the approval, so nothing was signed (the request was answered busy).
         * [refusal] says why. */
        JOURNAL_REFUSED,
    }

    /** Re-read the seam. Returns true when the confirm screen must be shown — either a request is HELD, or the
     * seam could not be read at all ([fault]). A NEW token replaces the projection wholesale rather than patching
     * it, so the screen can never show one request's wallet beside another's digest. */
    fun refresh(): Boolean {
        // BEFORE the early returns below. A receipt arrives on a session where nothing is held any more —
        // that is the normal state after a signature — so a poll placed after the "nothing pending" return
        // would never run on the one path that can produce one.
        readReceipt()
        val held = try {
            seam.pendingSignature()
        } catch (t: Throwable) {
            // Two very different causes land here and NEITHER may be read as "nothing is held": a closed session, and
            // the core's fail-loud on a request shape this build cannot render.
            if (fault == null) {
                log.fault("cannot read the pending request", t)
                // A request this build cannot render still needs the person; one already on screen was cued.
                if (request == null && !cuedUnread) {
                    cuedUnread = true
                    onArrived()
                }
            }
            fault = UiMessage.ofRefusal(t, R.string.session_fault_unreadable_request)
            request = null
            return true
        }
        if (fault != null) log("the pending request can be read again")
        fault = null
        if (held == null) {
            cuedUnread = false
            val gone = request
            if (gone != null) {
                // The desktop took it back: said on the screen rather than closing it without a word.
                if (runCatching { seam.withdrawnToken() }.getOrDefault(0L) == gone.token) {
                    recordDecision(Decision.WITHDRAWN, gone)
                    journal.signingEnded(gone, JournalOutcome.WITHDRAWN)
                    log("pending request withdrawn by the desktop")
                } else {
                    log("pending request is gone (resolved or swept)")
                }
            }
            request = null
            return false
        }
        if (request?.token != held.token) {
            request = DeviceSignRequest.of(held)
            recordDecision(null)
            log("holding a ${held.kind} request for a human decision (${held.urns.size} item(s))")
        }
        if (held.token != lastCuedToken) {
            // By token, not by what is on screen: a transient read fault must not cue the same request again.
            lastCuedToken = held.token
            if (!cuedUnread) onArrived()
        }
        cuedUnread = false
        return true
    }

    /** Ask the seam whether the desktop has said our signature reached the network. Only while a [Decision.SIGNED]
     * stands: any other decision means nothing of ours is out there, so a receipt read then could only belong to
     * some earlier operation. */
    private fun readReceipt() {
        if (decision != Decision.SIGNED || sent != null) return
        val receipt = try {
            seam.broadcastReceipt()
        } catch (t: Throwable) {
            // Total by contract, so this is a build-level surprise rather than a lifecycle one. It costs the
            // user only the "sent" line, never the outcome they already have, so it is logged and dropped.
            log("cannot read the broadcast receipt: ${t.message}")
            return
        } ?: return
        sent = receipt
        approvalSeq?.let { journal.broadcast(receipt, it) }
        log("the desktop broadcast our signature: ${receipt.txHash}")
    }

    /** Relay a human APPROVAL of the request named by [token] — the token of the projection the user actually
     * READ, passed back by the screen. A finger already past the slider's threshold when that swap lands would
     * then approve a request the user never saw. Blocking (the journal's write): never on the main thread. */
    fun approve(token: Long) {
        val shown = request
        if (shown?.token != token) {
            log("approve for a token that is no longer on screen — ignored")
            return
        }
        if (!approving.compareAndSet(0L, token)) {
            log("approve while an approval is being recorded — ignored")
            return
        }
        try {
            val written = journal.approval(shown)
            if (written !is DurableResult.Written) {
                refuseUnjournaled(shown, (written as DurableResult.Refused).cause)
                return
            }
            val decided = try {
                when (seam.approve(token)) {
                    SapSession.ApproveOutcome.SIGNED -> Decision.SIGNED
                    SapSession.ApproveOutcome.SIGN_FAILED -> Decision.SIGN_FAILED
                    SapSession.ApproveOutcome.STALE -> Decision.LATE
                }
            } catch (t: Throwable) {
                classify(t, "approve")
            }
            recordDecision(decided, shown)
            approvalSeq = written.entry.seq
            journal.result(shown, outcomeOf(decided), written.entry.seq)
            request = null
            if (decided == Decision.SIGN_FAILED) log.fault("decision: $decision") else log("decision: $decision")
        } finally {
            approving.compareAndSet(token, 0L)
        }
    }

    // The journal refused the approval: nothing is signed, the desktop hears busy, the screen says why.
    private fun refuseUnjournaled(shown: DeviceSignRequest, cause: DurableResult.Cause) {
        runCatching { seam.abandon(shown.token, SapSession.FailReason.BUSY) }
        recordDecision(Decision.JOURNAL_REFUSED, shown)
        refusal = cause
        journal.result(shown, JournalOutcome.JOURNAL_REFUSED, null, cause)
        request = null
        log.fault("decision: $decision ($cause)")
    }

    /** Relay a human REJECTION of [token]. [Decision.LATE] when the seam reports it stale (nothing was sent). */
    fun reject(token: Long) = relayRejection(token, byWindow = false)

    /** Relays the deadline of [token]: its window ran out before anyone answered. The rejection carries that
     * reason, never the person's. [Decision.TIMED_OUT] once sealed, [Decision.LATE] when stale. */
    fun expire(token: Long) = relayRejection(token, byWindow = true, unopened = false)

    /** [expire] for a request held past its open-by deadline without its screen ever shown: the same SIGN_REJECT,
     * and the journal says it was never opened. */
    fun expireUnopened(token: Long) = relayRejection(token, byWindow = true, unopened = true)

    private fun relayRejection(token: Long, byWindow: Boolean, unopened: Boolean = false) {
        val what = if (byWindow) "expire" else "reject"
        val shown = request
        if (shown?.token != token) {
            log("$what for a token that is no longer on screen — ignored")
            return
        }
        if (approving.get() == token) {
            log("$what while its approval is being recorded — ignored")
            return
        }
        // A request a system rule blocked is declined as the rule's refusal, also when its window ran out: the block,
        // not the silence, is why it cannot be signed.
        val blocked = shown.policyBlocked
        recordDecision(
            try {
                val reason = when {
                    blocked -> SapSession.RejectReason.POLICY
                    byWindow -> SapSession.RejectReason.TIMED_OUT
                    else -> SapSession.RejectReason.USER
                }
                when {
                    !seam.reject(token, reason) -> Decision.LATE
                    reason == SapSession.RejectReason.TIMED_OUT -> Decision.TIMED_OUT
                    else -> Decision.REJECTED
                }
            } catch (t: Throwable) {
                classify(t, what)
            },
            shown,
        )
        val outcome = when {
            decision == Decision.REJECTED && blocked -> JournalOutcome.DECLINED_BY_RULE
            decision == Decision.REJECTED -> JournalOutcome.DECLINED
            decision == Decision.TIMED_OUT && unopened -> JournalOutcome.HELD_EXPIRED
            else -> outcomeOf(decision!!)
        }
        journal.signingEnded(shown, outcome)
        request = null
        log("decision: $decision")
    }

    // The journal's word for a decision the seam reported.
    private fun outcomeOf(d: Decision): JournalOutcome = when (d) {
        Decision.SIGNED -> JournalOutcome.SIGNED
        Decision.REJECTED -> JournalOutcome.DECLINED
        Decision.TIMED_OUT -> JournalOutcome.TIMED_OUT
        Decision.SIGN_FAILED -> JournalOutcome.SIGN_FAILED
        Decision.LATE -> JournalOutcome.LATE
        Decision.WITHDRAWN -> JournalOutcome.WITHDRAWN
        Decision.SESSION_GONE -> JournalOutcome.LINK_CLOSED
        Decision.DEVICE_FAULT -> JournalOutcome.DEVICE_FAULT
        Decision.JOURNAL_REFUSED -> JournalOutcome.JOURNAL_REFUSED
    }

    /** What a throw from the session means: a closed session is [Decision.SESSION_GONE]; anything else is a
     * request this build does not understand, [Decision.DEVICE_FAULT]. */
    private fun classify(t: Throwable, what: String): Decision {
        val closed = runCatching { seam.pendingSignature() }.isFailure
        log.fault("$what failed, session closed: $closed", t)
        return if (closed) Decision.SESSION_GONE else Decision.DEVICE_FAULT
    }

    /** The link is gone: whatever was held can no longer be decided, and no reply can reach the peer. Dropping it
     * erases the outcome notice the user is owed, and — worse — makes a decision that lands a moment later a
     * silent no-op, so a user who slid to sign as the link dropped is told nothing at all. */
    fun linkLost() {
        val shown = request
        if (shown != null) {
            recordDecision(Decision.SESSION_GONE, shown)
            journal.signingEnded(shown, JournalOutcome.LINK_CLOSED)
            request = null
            log("the link went away with a request held — nothing was sent")
        }
        fault = null
    }

    /** Abandons whatever is held because this screen is going away and NOBODY decided; returns whether anything
     * was abandoned (so whether the caller owes its transport a flush). */
    fun abandon(): Boolean {
        val shown = request
        val abandoned = runCatching { seam.abandonPending(SapSession.FailReason.BUSY) }.getOrDefault(false)
        if (abandoned) log("abandoned a held request on exit (busy)")
        if (abandoned && shown != null) journal.signingEnded(shown, JournalOutcome.ABANDONED)
        request = null
        fault = null
        cuedUnread = false
        return abandoned
    }

    /** Record whether the transport carried the standing [decision]'s answer away ([ok]). It settles once: a no-op
     * with no decision or once [delivered] is known, so a later flush never rewrites an answer that already left. */
    fun markDelivered(ok: Boolean) {
        if (decision != null && delivered == null) delivered = ok
    }

    /** Clear the last decision once the screen has shown it. */
    fun clearDecision() {
        recordDecision(null)
    }

    /** THE ONLY WRITER of [decision], because [sent] and [delivered] belong to the decision they were read beside
     * and must never outlive it. A second writer that forgot the receipt would leave one transaction's hash
     * standing under the next operation's outcome. */
    private fun recordDecision(next: Decision?, about: DeviceSignRequest? = null) {
        decision = next
        decided = about.takeIf { next != null }
        sent = null
        delivered = null
        refusal = null
        approvalSeq = null
    }

    private companion object {
        const val TAG = "DeviceConfirm"
    }
}
