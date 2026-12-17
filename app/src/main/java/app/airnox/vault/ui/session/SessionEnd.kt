package app.airnox.vault.ui.session

import androidx.annotation.StringRes
import app.airnox.vault.R
import app.airnox.vault.device.StallPhase
import app.airnox.vault.transport.SapSession

/** How a device session ENDED, and what the user may do next. Two exits, because people send several transactions
 * in a row: "Sign another" re-opens a session with the SAME desktop instead of walking the entry path again. On QR
 * the re-arm is a CAMERA, the user's next step, which "Sign another" names. */
internal data class SessionEnd(
    /** What the user is told, in their own words. */
    @StringRes val message: Int,
    /** Whether re-opening a session with the same desktop is worth offering. */
    val canSignAnother: Boolean,
) {
    companion object {

        /** Read the ending off the phase the session finished in. An unexpected end after this session
         * [releasedSignature] sends the person to the desktop first ([SIGNED_THEN_LOST]), as over BLE. CLOSED says
         * "finished" only after [syncFinished] ([closed]). */
        fun of(
            phase: SapSession.Phase,
            releasedSignature: Boolean = false,
            syncFinished: Boolean = false,
        ): SessionEnd = when (phase) {
            SapSession.Phase.CLOSED -> closed(syncFinished)
            SapSession.Phase.UNPAIRED -> SessionEnd(
                // Nothing to re-open: the desktop removed this phone, so resolving the peer would refuse
                // before a camera was ever shown.
                message = R.string.session_end_unpaired,
                canSignAnother = false,
            )
            else -> SessionEnd(
                // An unexpected end is exactly the case where trying again is the reasonable next move.
                message = if (releasedSignature) SIGNED_THEN_LOST else R.string.session_end_unexpected,
                canSignAnother = true,
            )
        }

        /** The ending of a session that ran over BLE: whether to offer a second exit is the QR rule (an unpaired
         * desktop is unreachable on any link); only the words differ. [bluetoothOff] changes only words and is not
         * consulted for CLOSED or UNPAIRED. */
        fun overBluetooth(
            phase: SapSession.Phase,
            bluetoothOff: Boolean,
            stalled: StallPhase? = null,
            releasedSignature: Boolean = false,
            syncFinished: Boolean = false,
        ): SessionEnd = when (phase) {
            SapSession.Phase.CLOSED -> closed(syncFinished)
            SapSession.Phase.UNPAIRED -> SessionEnd(
                message = R.string.session_end_unpaired,
                canSignAnother = false,
            )
            else -> SessionEnd(
                message = when {
                    stalled == StallPhase.BLE_SESSION_IDLE -> IDLE_ENDED
                    releasedSignature -> SIGNED_THEN_LOST
                    bluetoothOff -> BLUETOOTH_OFF_HERE
                    else -> DESKTOP_UNREACHABLE
                },
                canSignAnother = true,
            )
        }

        /** An authenticated SESSION_CLOSE. It carries no reason, so a desktop that cancelled and one that finished
         * close alike; "finished" is said only when this session served a sync's final read ([syncFinished], the
         * driver's sync cue), and any other close is named without a claim about what the desktop did. */
        private fun closed(syncFinished: Boolean) = SessionEnd(
            message = if (syncFinished) SYNC_FINISHED else R.string.session_end_closed,
            canSignAnother = true,
        )

        /** A close after this session served the sync's final read: the one close known to end finished work. */
        @StringRes
        val SYNC_FINISHED: Int = R.string.session_end_sync_finished

        /** The unexplained end the phone CAN name: its own radio is off, so nothing was reaching it. */
        @StringRes
        val BLUETOOTH_OFF_HERE: Int = R.string.session_end_bluetooth_off_here

        /** The unexplained end the phone CANNOT name. Hedged on purpose: a desktop that ended deliberately says so
         * with SESSION_CLOSE, so the absence of that notice is precisely the case where the phone must not sound
         * certain. */
        @StringRes
        val DESKTOP_UNREACHABLE: Int = R.string.session_end_desktop_unreachable

        /** An unexplained end after this phone released a signature. Not "start again": the desktop may hold the
         * signature already, and a second one for the same transfer is how it gets sent twice. */
        @StringRes
        val SIGNED_THEN_LOST: Int = R.string.session_end_signed_then_lost

        /** Whether a QR screen that started over says [SIGNED_THEN_LOST] of the session it replaced
         * ([signedBefore]): always, unless the new session's [ending] says those very words. */
        fun warnsOfTheSessionBefore(signedBefore: Boolean, ending: SessionEnd?): Boolean =
            signedBefore && ending?.message != SIGNED_THEN_LOST

        /** A live link whose desktop sent no request for the idle limit: the phone ended it, and says so. */
        @StringRes
        val IDLE_ENDED: Int = R.string.session_stall_idle_ended

        /** The exits, worded once so both the screens and their tests name them the same way. */
        @StringRes
        val SIGN_ANOTHER: Int = R.string.session_end_sign_another

        /** BLE's second exit. It is NOT [SIGN_ANOTHER]: over BLE the tap re-arms the ADVERTISEMENT and then the
         * phone waits for the desktop to come back, so a label promising a signature would describe the hoped-for
         * outcome rather than the next thing that happens. */
        @StringRes
        val WAIT_FOR_ANOTHER: Int = R.string.session_end_wait_for_another

        @StringRes
        val FINISHED: Int = R.string.session_end_finished

        /** What the BLE second exit actually does, said out loud — a radio that starts broadcasting again. */
        @StringRes
        val ADVERTISE_AGAIN_EXPLANATION: Int = R.string.session_end_advertise_again
    }
}
