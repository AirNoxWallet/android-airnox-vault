package app.airnox.vault.ui.session

import app.airnox.vault.R
import org.junit.Assert.assertEquals
import org.junit.Test

/** Which decision notice carries a picture. The fingerprint says "a signature is going back to the desktop". */
class DecisionIconTest {

    @Test
    fun onlyASignatureGoingBackCarriesTheFingerprint() {
        DeviceConfirmState.Decision.entries.forEach { decision ->
            val expected = if (decision == DeviceConfirmState.Decision.SIGNED) R.drawable.ic_fingerprint else null
            assertEquals("the picture for $decision", expected, decisionIcon(decision))
        }
    }
}
