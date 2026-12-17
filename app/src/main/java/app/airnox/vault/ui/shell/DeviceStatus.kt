package app.airnox.vault.ui.shell

import androidx.annotation.StringRes
import app.airnox.vault.R

/** What this phone is doing for a desktop right now, in one word, for the top bar. There is no "signing": a held
 * question always takes the screen. */
enum class DeviceStatus(@StringRes val label: Int) {
    IDLE(R.string.shell_status_idle),
    FINDABLE(R.string.shell_status_findable),
    CONNECTED(R.string.shell_status_connected),
    SYNCING(R.string.shell_status_syncing),
    PAIRING(R.string.shell_status_pairing),
    BLUETOOTH_OFF(R.string.shell_status_bluetooth_off),
}

/** The status the facts add up to. [servedRecently]: the session answered a request within the last few seconds;
 * the protocol has no "a sync is running" signal (a sync is ordinary requests), so the window turns a stream of
 * them into one word. */
fun deviceStatusOf(
    bluetoothOff: Boolean,
    advertising: Boolean,
    centralConnected: Boolean,
    servedRecently: Boolean,
    pairing: Boolean,
): DeviceStatus = when {
    bluetoothOff -> DeviceStatus.BLUETOOTH_OFF
    pairing -> DeviceStatus.PAIRING
    centralConnected && servedRecently -> DeviceStatus.SYNCING
    centralConnected -> DeviceStatus.CONNECTED
    advertising -> DeviceStatus.FINDABLE
    else -> DeviceStatus.IDLE
}
