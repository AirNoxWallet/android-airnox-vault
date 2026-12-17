package app.airnox.vault.ui.session

import app.airnox.vault.R
import app.airnox.vault.text.UiMessage
import app.airnox.vault.transport.SapGattPeripheral
import org.junit.Assert.assertEquals
import org.junit.Test

/** The line a LIVE BLE session screen shows, and the priority order behind it. */
class BleSessionStatusLineTest {

    @Test
    fun `the radio outranks a stale connected flag`() {
        // The exact live failure: the last callback still says connected, the adapter says off.
        assertEquals(
            BleSessionStatusLine.BLUETOOTH_OFF_HERE,
            BleSessionStatusLine.overBluetooth(
                screen = BleResponderScreen.CardRouted, centralConnected = true, bluetoothOff = true, advertising = true),
        )
    }

    @Test
    fun `the radio outranks a stale advertising flag`() {
        assertEquals(
            BleSessionStatusLine.BLUETOOTH_OFF_HERE,
            BleSessionStatusLine.overBluetooth(
                screen = BleResponderScreen.CardRouted, centralConnected = false, bluetoothOff = true, advertising = true),
        )
    }

    @Test
    fun `a radio that is off is named whatever the callbacks last said`() {
        // Neither callback-derived flag may produce a different answer while the adapter is off.
        for (connected in listOf(false, true)) {
            for (advertising in listOf(false, true)) {
                assertEquals(
                    BleSessionStatusLine.BLUETOOTH_OFF_HERE,
                    BleSessionStatusLine.overBluetooth(BleResponderScreen.CardRouted, connected, bluetoothOff = true, advertising = advertising),
                )
            }
        }
    }

    @Test
    fun `with the radio on a connected desktop is reported`() {
        assertEquals(
            BleSessionStatusLine.DESKTOP_CONNECTED,
            BleSessionStatusLine.overBluetooth(
                screen = BleResponderScreen.CardRouted, centralConnected = true, bluetoothOff = false, advertising = true),
        )
    }

    @Test
    fun `with the radio on and nothing connected the screen waits`() {
        assertEquals(
            BleResponderScreen.CardRouted.waitingLine,
            BleSessionStatusLine.overBluetooth(
                screen = BleResponderScreen.CardRouted, centralConnected = false, bluetoothOff = false, advertising = true),
        )
    }

    @Test
    fun `before the peripheral reports back the screen says it is starting`() {
        assertEquals(
            BleSessionStatusLine.STARTING,
            BleSessionStatusLine.overBluetooth(
                screen = BleResponderScreen.CardRouted, centralConnected = false, bluetoothOff = false, advertising = false),
        )
    }

    @Test
    fun `the running lines are not the ending lines`() {
        // The waiting line and the ENDING line are different sentences on purpose — one is recoverable and
        // says so, the other reports a session that is over.
        assertEquals(false, BleSessionStatusLine.BLUETOOTH_OFF_HERE == SessionEnd.BLUETOOTH_OFF_HERE)
    }

    // ---- The stack's refusal on a radio that is off ----------------------------------------

    private val unavailable = SapGattPeripheral.NOT_AVAILABLE

    @Test
    fun `a peripheral refused on a radio that is not on leaves the status line to say it`() {
        // The responder started with Bluetooth off: the status line already says the responder's own sentence,
        // and the peripheral's refusal under it would contradict it.
        assertEquals(false, BleSessionStatusLine.showsLastError(unavailable, radioOn = false))
    }

    @Test
    fun `the same refusal with the radio on is the only explanation there is, and stays`() {
        // On, and still no peripheral: a stack without an advertiser. Nothing else on the screen says why.
        assertEquals(true, BleSessionStatusLine.showsLastError(unavailable, radioOn = true))
    }

    @Test
    fun `every other error is shown whatever the radio says`() {
        for (radioOn in listOf(false, true)) {
            assertEquals(true, BleSessionStatusLine.showsLastError(UiMessage.Verbatim("could not open the GATT server"), radioOn))
            assertEquals(true, BleSessionStatusLine.showsLastError(UiMessage.of(R.string.session_step_dropped), radioOn))
        }
        assertEquals(false, BleSessionStatusLine.showsLastError(null, radioOn = true))
    }
}
