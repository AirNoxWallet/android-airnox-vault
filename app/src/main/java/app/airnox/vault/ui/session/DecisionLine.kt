package app.airnox.vault.ui.session

import androidx.annotation.StringRes
import app.airnox.vault.R
import app.airnox.vault.journal.DurableResult

/** The line a decision notice says. It says the desktop has the answer only when that delivery is known, and
 * promises a broadcast only for a transaction. Pure. */
internal object DecisionLine {

    /** The notice's line for [decision]. Takes [sent], whether the desktop's broadcast receipt stands beside it;
     * [delivered], whether the answer left this device (null while unknown); [isMessage], whether a message was
     * signed; and the journal's [refusal] for [DeviceConfirmState.Decision.JOURNAL_REFUSED]. */
    @StringRes
    fun of(
        decision: DeviceConfirmState.Decision,
        sent: Boolean,
        delivered: Boolean?,
        isMessage: Boolean,
        refusal: DurableResult.Cause? = null,
    ): Int {
        val told = delivered == true
        return when (decision) {
            // Only the desktop can report a broadcast: until then a sent signature and a discarded one look the same
            // from here, so no line before it claims the network has it.
            DeviceConfirmState.Decision.SIGNED -> when {
                sent -> R.string.session_decision_sent
                told && isMessage -> R.string.session_decision_signed_message
                told -> R.string.session_decision_signed
                else -> R.string.session_decision_signed_here
            }
            DeviceConfirmState.Decision.REJECTED ->
                if (told) R.string.session_decision_rejected else R.string.session_decision_rejected_here
            DeviceConfirmState.Decision.TIMED_OUT ->
                if (told) R.string.session_decision_timed_out else R.string.session_decision_timed_out_here
            DeviceConfirmState.Decision.SIGN_FAILED ->
                if (told) R.string.session_decision_sign_failed else R.string.session_decision_sign_failed_here
            DeviceConfirmState.Decision.LATE -> R.string.session_decision_late
            DeviceConfirmState.Decision.WITHDRAWN -> R.string.session_decision_withdrawn
            DeviceConfirmState.Decision.SESSION_GONE -> R.string.session_decision_session_gone
            DeviceConfirmState.Decision.DEVICE_FAULT -> R.string.session_decision_device_fault
            DeviceConfirmState.Decision.JOURNAL_REFUSED -> journalRefusalText(refusal)
        }
    }
}
