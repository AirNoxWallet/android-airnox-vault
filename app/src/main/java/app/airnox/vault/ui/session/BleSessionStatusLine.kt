package app.airnox.vault.ui.session

import androidx.annotation.StringRes
import app.airnox.vault.R
import app.airnox.vault.text.UiMessage
import app.airnox.vault.transport.SapGattPeripheral

/** What a BLE session screen says while it is running. Pure, so the order of the reasons can be tested. */
internal object BleSessionStatusLine {

    /** A desktop is on the link and asking for things. */
    @StringRes
    val DESKTOP_CONNECTED: Int = R.string.session_status_desktop_connected

    /** This phone's own radio is off. */
    @StringRes
    val BLUETOOTH_OFF_HERE: Int = R.string.session_status_bluetooth_off

    /** The peripheral has been asked to start and has not reported back. */
    @StringRes
    val STARTING: Int = R.string.session_status_starting

    /** The line for a live BLE session screen, in priority order — see the class note for why [bluetoothOff]
     * outranks both callback-derived flags. */
    @StringRes
    fun overBluetooth(
        screen: BleResponderScreen,
        centralConnected: Boolean,
        bluetoothOff: Boolean,
        advertising: Boolean,
    ): Int = when {
        bluetoothOff -> BLUETOOTH_OFF_HERE
        centralConnected -> DESKTOP_CONNECTED
        // The ONE line that is not true of both screens: the card-routed one is finishing an onboarding it was
        // scanned into, the card-free one is standing open for any paired desktop.
        advertising -> screen.waitingLine
        else -> STARTING
    }

    /** What the peripheral reports when it cannot use the radio, exactly as the controller records it. */
    val PERIPHERAL_UNAVAILABLE: UiMessage = SapGattPeripheral.NOT_AVAILABLE

    /** Whether the controller's last error is shown beside the status line. While the radio is not on, the line
     * already says the same and how to fix it; with the radio on, the error is the only explanation. */
    fun showsLastError(lastError: UiMessage?, radioOn: Boolean): Boolean =
        lastError != null && !(lastError == PERIPHERAL_UNAVAILABLE && !radioOn)
}
