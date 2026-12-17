package app.airnox.vault.ui.session

import app.airnox.vault.R
import app.airnox.vault.journal.DurableResult
import app.airnox.vault.ui.session.DeviceConfirmState.Decision
import org.junit.Assert.assertEquals
import org.junit.Test

/** What a decision notice may claim. The desktop's only word on a broadcast is its receipt, and the transport's
 * only word on an answer is whether the flush after it carried it off this device. */
class DecisionLineTest {

    private fun line(
        decision: Decision,
        delivered: Boolean?,
        isMessage: Boolean = false,
        sent: Boolean = false,
    ) = DecisionLine.of(decision, sent, delivered, isMessage)

    @Test
    fun aSignedMessageThatLeftSaysItWentBackAndPromisesNoBroadcast() {
        assertEquals(R.string.session_decision_signed_message, line(Decision.SIGNED, true, isMessage = true))
        assertEquals(R.string.session_decision_signed, line(Decision.SIGNED, true, isMessage = false))
    }

    @Test
    fun aSignatureThatDidNotLeaveOrIsNotKnownToHaveLeftSaysOnlyThatItWasSigned() {
        for (isMessage in listOf(false, true)) {
            assertEquals(R.string.session_decision_signed_here, line(Decision.SIGNED, false, isMessage))
            assertEquals(R.string.session_decision_signed_here, line(Decision.SIGNED, null, isMessage))
        }
    }

    @Test
    fun aReceiptIsTheLastLegWhateverTheFlushSaid() {
        for (delivered in listOf(true, false, null)) {
            assertEquals(R.string.session_decision_sent, line(Decision.SIGNED, delivered, sent = true))
        }
    }

    @Test
    fun aDeclineSaysTheDesktopWasToldOnlyOnceItWas() {
        assertEquals(R.string.session_decision_rejected, line(Decision.REJECTED, true))
        assertEquals(R.string.session_decision_rejected_here, line(Decision.REJECTED, false))
        assertEquals(R.string.session_decision_rejected_here, line(Decision.REJECTED, null))
    }

    @Test
    fun aTimeoutSaysTheDesktopWasToldOnlyOnceItWas() {
        assertEquals(R.string.session_decision_timed_out, line(Decision.TIMED_OUT, true))
        assertEquals(R.string.session_decision_timed_out_here, line(Decision.TIMED_OUT, false))
        assertEquals(R.string.session_decision_timed_out_here, line(Decision.TIMED_OUT, null))
    }

    @Test
    fun aFailedSignatureSaysTheDesktopWasToldOnlyOnceItWas() {
        assertEquals(R.string.session_decision_sign_failed, line(Decision.SIGN_FAILED, true))
        assertEquals(R.string.session_decision_sign_failed_here, line(Decision.SIGN_FAILED, false))
        assertEquals(R.string.session_decision_sign_failed_here, line(Decision.SIGN_FAILED, null))
    }

    /** Every decision, a transaction with no receipt: the line for delivered true, false and null. */
    private val table: Map<Decision, Triple<Int, Int, Int>> = mapOf(
        Decision.SIGNED to Triple(
            R.string.session_decision_signed, R.string.session_decision_signed_here,
            R.string.session_decision_signed_here,
        ),
        Decision.REJECTED to Triple(
            R.string.session_decision_rejected, R.string.session_decision_rejected_here,
            R.string.session_decision_rejected_here,
        ),
        Decision.TIMED_OUT to Triple(
            R.string.session_decision_timed_out, R.string.session_decision_timed_out_here,
            R.string.session_decision_timed_out_here,
        ),
        Decision.SIGN_FAILED to Triple(
            R.string.session_decision_sign_failed, R.string.session_decision_sign_failed_here,
            R.string.session_decision_sign_failed_here,
        ),
        Decision.LATE to Triple(
            R.string.session_decision_late, R.string.session_decision_late, R.string.session_decision_late,
        ),
        Decision.WITHDRAWN to Triple(
            R.string.session_decision_withdrawn, R.string.session_decision_withdrawn,
            R.string.session_decision_withdrawn,
        ),
        Decision.SESSION_GONE to Triple(
            R.string.session_decision_session_gone, R.string.session_decision_session_gone,
            R.string.session_decision_session_gone,
        ),
        Decision.DEVICE_FAULT to Triple(
            R.string.session_decision_device_fault, R.string.session_decision_device_fault,
            R.string.session_decision_device_fault,
        ),
        Decision.JOURNAL_REFUSED to Triple(
            R.string.journal_refused_fault, R.string.journal_refused_fault, R.string.journal_refused_fault,
        ),
    )

    @Test
    fun everyDecisionHasItsLineForEachDeliveryAndANewOneFailsUntilMapped() {
        assertEquals("every decision is in the table", Decision.entries.toSet(), table.keys)
        Decision.entries.forEach { decision ->
            val (told, notTold, unknown) = table.getValue(decision)
            assertEquals("$decision, delivered", told, line(decision, true))
            assertEquals("$decision, not delivered", notTold, line(decision, false))
            assertEquals("$decision, delivery unknown", unknown, line(decision, null))
        }
    }

    @Test
    fun aJournalRefusalKeepsItsCauseWhateverTheFlushSaid() {
        for (delivered in listOf(true, false, null)) {
            assertEquals(
                R.string.journal_refused_storage,
                DecisionLine.of(
                    Decision.JOURNAL_REFUSED, false, delivered, false, DurableResult.Cause.STORAGE,
                ),
            )
        }
    }
}
