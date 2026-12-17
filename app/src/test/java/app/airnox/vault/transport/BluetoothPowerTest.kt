package app.airnox.vault.transport

import android.bluetooth.BluetoothAdapter
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Reading an adapter state as "off, or on its way off". Only the MAPPING is pinned here — the receiver half needs
 * a device. */
class BluetoothPowerTest {

    @Test
    fun `off and turning off both count as off`() {
        // TURNING_OFF counts because the radio is already refusing work by then. A user who just tapped the
        // toggle must not be shown "lost the connection to the desktop" for the second the stack takes to
        // finish — that blames the desktop for something they did.
        assertTrue(bluetoothIsOff(BluetoothAdapter.STATE_OFF))
        assertTrue(bluetoothIsOff(BluetoothAdapter.STATE_TURNING_OFF))
    }

    @Test
    fun `a live or reviving radio is not off`() {
        assertFalse(bluetoothIsOff(BluetoothAdapter.STATE_ON))
        assertFalse(bluetoothIsOff(BluetoothAdapter.STATE_TURNING_ON))
    }

    @Test
    fun `an unreadable state claims nothing`() {
        // The absent-extra default. Silence is not evidence the user switched their radio off, and saying so
        // would send them to fix a setting that was never the problem — so an unknown state reads as ON.
        assertFalse(bluetoothIsOff(BluetoothAdapter.ERROR))
    }

    @Test
    fun `only a fully raised adapter counts as on`() {
        // TURNING_ON is deliberately NEITHER off nor on: the wording half must not call it off, and anything
        // that BUILDS on the radio must not act yet — SapGattPeripheral captures its advertiser once, so a
        // peripheral constructed there is dead for its whole life.
        assertTrue(bluetoothIsOn(BluetoothAdapter.STATE_ON))
        assertFalse(bluetoothIsOn(BluetoothAdapter.STATE_TURNING_ON))
        assertFalse(bluetoothIsOn(BluetoothAdapter.STATE_OFF))
        assertFalse(bluetoothIsOn(BluetoothAdapter.STATE_TURNING_OFF))
        assertFalse(bluetoothIsOn(BluetoothAdapter.ERROR))
        // The two readers are not each other's negation, and TURNING_ON is exactly where that shows.
        assertFalse(bluetoothIsOff(BluetoothAdapter.STATE_TURNING_ON))
        assertFalse(bluetoothIsOn(BluetoothAdapter.STATE_TURNING_ON))
    }
}
