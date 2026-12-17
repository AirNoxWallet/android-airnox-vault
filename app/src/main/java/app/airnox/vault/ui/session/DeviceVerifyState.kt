package app.airnox.vault.ui.session

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.airnox.vault.R
import app.airnox.vault.device.VerifySeam
import app.airnox.vault.diag.LogcatSteps
import app.airnox.vault.diag.StepLog
import app.airnox.vault.journal.JournalOutcome
import app.airnox.vault.text.UiMessage
import app.airnox.vault.transport.SapSession
import app.airnox.vault.wallet.MhdaUrn

/** The DISPLAY projection of a held VERIFY_ADDR ([SapSession.PendingVerify]) — what the verify screen renders.
 * Every field is device-verified: the URN the device parsed, the address it derived from its own seed, the chain
 * read from that URN. */
data class DeviceVerifyRequest(
    val token: Long,
    val urn: String,
    val address: String,
    val walletId: String,
    val chainKey: String,
    val chainTitle: String,
    /** The TON wallet contract [address] is derived under ("v4r2"); empty when the request named none. */
    val walletVersion: String = "",
    /** When this device adopted the request, on [DeviceVerifyState]'s clock; null for a request built elsewhere. */
    val adoptedAtMs: Long? = null,
) {
    /** [walletVersion] the way the desktop names the contract ("V4R2"); empty when none is named. */
    val contractLabel: String get() = DeviceSignRequest.contractLabel(walletVersion)

    /** The `dp:` segment of the URN — the derivation path, the most human-legible part of it. */
    val derivationPath: String get() = MhdaUrn.segment(urn, "dp") ?: ""

    /** The `dt:` segment — the derivation scheme (bip44 / bip84 / slip10 / root). */
    val derivationType: String get() = MhdaUrn.segment(urn, "dt") ?: ""

    companion object {
        /** Project a held verification for display. Pure: no native call, no I/O. */
        fun of(pending: SapSession.PendingVerify, adoptedAtMs: Long? = null): DeviceVerifyRequest = DeviceVerifyRequest(
            token = pending.token,
            urn = pending.urn,
            address = pending.address,
            walletId = pending.wi,
            chainKey = pending.chainKey,
            chainTitle = DeviceSignRequest.chainTitle(pending.chainKey),
            walletVersion = pending.walletVersion,
            adoptedAtMs = adoptedAtMs,
        )
    }
}

/** How the verify screen was left without a comparison, and what the desktop is told: Cancel and Back are the
 * user's refusal, the window running out is a timeout. */
enum class VerifyExit(val reason: SapSession.FailReason) {
    /** The user pressed Cancel. */
    CANCEL(SapSession.FailReason.REJECTED_BY_USER),

    /** The user pressed Back — the same choice, through the system's control. */
    BACK(SapSession.FailReason.REJECTED_BY_USER),

    /** The screen's own window ran out before the user answered. */
    DEADLINE(SapSession.FailReason.TIMED_OUT),
}

/** The human look over a held address verification, shared by every transport. It relays exactly one
 * acknowledgement and reports what happened: a late one is never shown as sent. */
class DeviceVerifyState(
    private val seam: VerifySeam,
    private val journal: SessionJournal,
    private val log: StepLog = LogcatSteps(TAG),
    // The monotonic clock the verify screen counts on, so a request's window starts when it was adopted.
    private val nowMs: () -> Long = { SystemClock.elapsedRealtime() },
) {

    /** What the seam holds, projected for display, or null when nothing is pending. */
    var request by mutableStateOf<DeviceVerifyRequest?>(null)
        private set

    /** Set when the seam could not be READ (the session is gone). The screen shows its fault form. */
    var fault by mutableStateOf<UiMessage?>(null)
        private set

    /** The outcome of the LAST acknowledge / abandon this state relayed; null until one is made. */
    var outcome by mutableStateOf<Outcome?>(null)
        private set

    /** Whether the verify screen must be on top: something is held, or something is wrong with what is held. */
    val needsUser: Boolean get() = request != null || fault != null

    /** How the seam answered a relayed look. */
    enum class Outcome {
        /** The derivation went back to the desktop: the user compared it here. */
        ACKNOWLEDGED,

        /** The request was already gone when the tap landed. The desktop received NOTHING for it. */
        LATE,

        /** The session itself is closed — the link dropped under the screen. Nothing was sent. */
        SESSION_GONE,

        /** The seam refused in a way this build does not understand (a token it never issued). Nothing was sent. */
        DEVICE_FAULT,
    }

    /** Reads the session again. True when the verify screen must be shown. A new token replaces everything at
     * once, so the screen can never show one request's chain beside another's address. */
    fun refresh(): Boolean {
        val held = try {
            seam.pendingVerify()
        } catch (t: Throwable) {
            if (fault == null) log.fault("cannot read the held verification", t)
            fault = UiMessage.ofRefusal(t, R.string.session_fault_unreadable_verify)
            request = null
            return true
        }
        if (fault != null) log("the held verification can be read again")
        fault = null
        if (held == null) {
            if (request != null) log("held verification is gone (answered or swept)")
            request = null
            return false
        }
        if (request?.token != held.token) {
            request = DeviceVerifyRequest.of(held, adoptedAtMs = nowMs())
            outcome = null
            log("holding an address for the user to compare (req ${held.reqId}, ${held.chainKey})")
        }
        return true
    }

    /** The user has compared the address named by [token] — the token of the projection they actually READ. */
    fun acknowledge(token: Long) {
        val shown = request
        if (shown?.token != token) {
            log("acknowledge for a token that is no longer on screen — ignored")
            return
        }
        outcome = try {
            if (seam.acknowledgeVerify(token)) Outcome.ACKNOWLEDGED else Outcome.LATE
        } catch (t: Throwable) {
            classify(t)
        }
        when (outcome) {
            Outcome.ACKNOWLEDGED -> journal.verificationEnded(shown, JournalOutcome.CONFIRMED)
            Outcome.SESSION_GONE -> journal.verificationEnded(shown, JournalOutcome.LINK_CLOSED)
            else -> Unit
        }
        request = null
        log("outcome: $outcome")
    }

    private fun classify(t: Throwable): Outcome {
        val closed = runCatching { seam.pendingVerify() }.isFailure
        log.fault("acknowledge failed, session closed: $closed", t)
        return if (closed) Outcome.SESSION_GONE else Outcome.DEVICE_FAULT
    }

    /** The link is gone: whatever was held can no longer be answered. Records it so the user is told. */
    fun linkLost() {
        val shown = request
        if (shown != null) {
            outcome = Outcome.SESSION_GONE
            journal.verificationEnded(shown, JournalOutcome.LINK_CLOSED)
            request = null
            log("the link went away with an address held — nothing was sent")
        }
        fault = null
    }

    /** Abandon whatever is held because this screen is going away without the user's look, telling the desktop
     * [reason] — never a silent drop, which would hang it and make every later verification answer busy anyway. */
    fun abandon(reason: SapSession.FailReason): Boolean {
        val shown = request
        val abandoned = runCatching { seam.abandonPendingVerify(reason) }.getOrDefault(false)
        if (abandoned) log("abandoned a held verification on exit (${reason.name.lowercase()}, code ${reason.code})")
        if (abandoned && shown != null) journal.verificationEnded(shown, endOf(reason))
        request = null
        fault = null
        return abandoned
    }

    // The journal's word for an exit the desktop is told [reason] for.
    private fun endOf(reason: SapSession.FailReason): JournalOutcome = when (reason) {
        SapSession.FailReason.REJECTED_BY_USER -> JournalOutcome.CANCELLED
        SapSession.FailReason.TIMED_OUT -> JournalOutcome.TIMED_OUT
        SapSession.FailReason.WALLET_LOCKED -> JournalOutcome.APP_LOCKED
        SapSession.FailReason.BUSY -> JournalOutcome.ABANDONED
    }

    /** Clear the last outcome once the screen has shown it. */
    fun clearOutcome() {
        outcome = null
    }

    private companion object {
        const val TAG = "DeviceVerify"
    }
}
