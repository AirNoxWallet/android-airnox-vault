package app.airnox.vault.ui.session

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.airnox.vault.device.NfcEndpoint
import app.airnox.vault.device.NfcHeldHost
import app.airnox.vault.diag.LogcatSteps
import app.airnox.vault.diag.StepLog
import app.airnox.vault.transport.SapSession
import app.airnox.vault.ui.notify.AttentionCues

/** The person's side of a signature or an address an NFC session holds: the confirm and verify states over the
 * link's session endpoint, re-read after every turn, and each answer relayed on the drive thread and then
 * [flush]ed to the card, so it goes out on the reader's next GET. */
class NfcHeldRequests(
    private val post: (() -> Unit) -> Boolean,
    private val flush: () -> Unit,
    private val log: StepLog = LogcatSteps(TAG),
    private val nowMs: () -> Long = { SystemClock.elapsedRealtime() },
    // The sign request's cue, told whether to vibrate; on the drive thread, must not block.
    private val signCue: (vibrate: Boolean) -> Unit = AttentionCues::signRequestArrived,
) : NfcHeldHost {

    /** The held signature and its decision, for the endpoint served last; null before any session. */
    var confirm by mutableStateOf<DeviceConfirmState?>(null)
        private set

    /** The held address and its outcome, for the endpoint served last; null before any session. */
    var verify by mutableStateOf<DeviceVerifyState?>(null)
        private set

    // Drive thread only.
    private var served: NfcEndpoint? = null

    override fun turn(endpoint: NfcEndpoint): Boolean {
        val signing = endpoint.signing ?: return false
        val verifying = endpoint.verifying ?: return false
        val journal = endpoint.journal ?: return false
        if (served !== endpoint) {
            served = endpoint
            log("a new session is served")
            confirm = DeviceConfirmState(signing, journal, log, onArrived = { signCue(false) })
            verify = DeviceVerifyState(verifying, journal, log, nowMs)
        }
        confirm?.refresh()
        verify?.refresh()
        return true
    }

    override fun ended(endpoint: NfcEndpoint) {
        if (served !== endpoint) return
        served = null
        confirm?.linkLost()
        verify?.linkLost()
    }

    /** Relay the person's APPROVAL of [token]. */
    fun approve(token: Long) = answer("approve") { confirm?.approve(token) }

    /** Relay the person's REJECTION of [token]. */
    fun reject(token: Long) = answer("reject") { confirm?.reject(token) }

    /** Relay the confirm screen's own deadline for [token]. */
    fun expire(token: Long) = answer("expire") { confirm?.expire(token) }

    /** Give up on a request this build cannot read, telling the desktop so. */
    fun giveUp() = answer("giveUp") { confirm?.abandon() }

    /** Relay the person's LOOK at the address named by [token]. */
    fun acknowledgeVerify(token: Long) = answer("acknowledgeVerify") { verify?.acknowledge(token) }

    /** Leave the held address unanswered, telling the desktop [reason]. */
    fun giveUpVerify(reason: SapSession.FailReason) = answer("giveUpVerify") { verify?.abandon(reason) }

    /** Take down the outcome notices; never a held question. */
    fun dismissNotices() = answer("dismissNotices", flushAfter = false) {
        confirm?.clearDecision()
        verify?.clearOutcome()
    }

    private fun answer(what: String, flushAfter: Boolean = true, block: () -> Unit) {
        val queued = post {
            try {
                block()
            } catch (t: Throwable) {
                log.fault("\"$what\" failed on the drive thread", t)
            }
            if (flushAfter) flush()
        }
        if (!queued) log.fault("the drive thread is gone; \"$what\" was dropped")
    }

    private companion object {
        const val TAG = "NfcHeld"
    }
}
