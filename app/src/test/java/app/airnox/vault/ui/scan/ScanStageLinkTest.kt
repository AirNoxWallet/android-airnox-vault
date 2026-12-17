package app.airnox.vault.ui.scan

import app.airnox.vault.text.UiMessage
import app.airnox.vault.transport.HostCardUri
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which scan stage holds the device's single link. Scanning holds nothing: Scan is a permanent tab, and a phone
 * parked on it must stay findable and keep a running sync. */
class ScanStageLinkTest {

    @Test
    fun `a viewfinder holds nothing`() {
        assertFalse(ScanDesktopController.Stage.Scanning.ownsTheLink())
    }

    @Test
    fun `an answer a desktop is about to read holds the link`() {
        assertTrue(
            ScanDesktopController.Stage.Showing(
                helloUri = "airnox-vault://hello", knownHex = null, knownName = null,
            ).ownsTheLink(),
        )
    }

    @Test
    fun `a route already handing off to a responder holds it too`() {
        assertTrue(
            ScanDesktopController.Stage.BleRouting(
                knownHex = null,
                knownName = null,
                pairUuid = "642e0d3c-4c29-484d-9800-9a219b15ef69",
                sessionUuid = "11111111-1111-4111-9111-111111111111",
            ).ownsTheLink(),
        )
    }

    @Test
    fun `a Bluetooth card waiting for the radio holds the link`() {
        // The kept card is answered by an advertisement the moment the radio returns, and a card-free responder
        // arming on the same edge would race it for the link.
        val card = checkNotNull(
            HostCardUri.parse(
                "airnox-vault://host?v=1&pk=QEFCQ0RFRkdISUpLTE1OT1BRUlNUVVZXWFlaW1xdXl8&t=oKGio6SlpqeoqaqrrK2urw&tr=ble",
            ),
        )
        assertTrue(ScanDesktopController.Stage.BluetoothOff(card).ownsTheLink())
    }

    @Test
    fun `a card that could not be answered holds nothing`() {
        assertFalse(ScanDesktopController.Stage.Failed(UiMessage.Verbatim("no")).ownsTheLink())
    }
}
