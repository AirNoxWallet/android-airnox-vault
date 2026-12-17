package app.airnox.vault.ui.pairing

import app.airnox.vault.R
import app.airnox.vault.device.SapPairingDriver
import app.airnox.vault.text.UiMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What the Bluetooth advertise step says when its handshake failed. A detected MITM is named there as on the QR
 * screen and the compare step, never flattened into the generic failure that invites a retry on the same link. */
class BleFailureTextTest {

    @Test
    fun `a detected MITM is named`() {
        assertEquals(R.string.pairing_outcome_mitm, bleFailureText(SapPairingDriver.Outcome.MitmDetected))
    }

    @Test
    fun `every other failure reads the generic line`() {
        for (outcome in listOf(
            SapPairingDriver.Outcome.RejectedByUser,
            SapPairingDriver.Outcome.Malformed,
            SapPairingDriver.Outcome.CardMismatch,
            SapPairingDriver.Outcome.NotConfirmed,
            SapPairingDriver.Outcome.NotAtCompareStep,
        )) {
            assertEquals("$outcome", R.string.pairing_ble_failed, bleFailureText(outcome))
        }
    }

    private val noSas = UiMessage.of(R.string.pairing_no_sas_readable)
    private val sendFailed = UiMessage.of(R.string.ble_could_not_send)

    @Test
    fun `a detected MITM shows its card under an earlier error`() {
        for (error in listOf(null, sendFailed, noSas)) {
            val shown = bleFailureCardText(SapPairingDriver.Outcome.MitmDetected, error)
            assertEquals("$error", R.string.pairing_outcome_mitm, shown)
        }
    }

    @Test
    fun `every other failure shows the generic card under an earlier error`() {
        for (outcome in listOf(
            SapPairingDriver.Outcome.RejectedByUser,
            SapPairingDriver.Outcome.Malformed,
            SapPairingDriver.Outcome.CardMismatch,
            SapPairingDriver.Outcome.NotConfirmed,
        )) {
            for (error in listOf(null, sendFailed)) {
                assertEquals("$outcome $error", R.string.pairing_ble_failed, bleFailureCardText(outcome, error))
            }
        }
    }

    @Test
    fun `a code that could not be read is said once`() {
        assertNull(bleFailureCardText(SapPairingDriver.Outcome.NotConfirmed, noSas))
    }

    @Test
    fun `the unreadable code's card hides no other failure`() {
        for (outcome in listOf(SapPairingDriver.Outcome.Malformed, SapPairingDriver.Outcome.CardMismatch)) {
            assertEquals("$outcome", R.string.pairing_ble_failed, bleFailureCardText(outcome, noSas))
        }
    }
}
