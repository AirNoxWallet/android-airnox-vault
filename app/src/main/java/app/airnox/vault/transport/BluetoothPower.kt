package app.airnox.vault.transport

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/** Whether this phone's own Bluetooth is off, live while [bluetoothRadio] is collected. It never changes trust,
 * forgets a peer or ends a session. */

/** Read an adapter state as "off, or on its way off". The radio is already refusing work by then, and the user who
 * just tapped the toggle should not be shown "lost the connection to the desktop" for the second it takes the
 * stack to finish — that would blame the desktop for something they did. */
internal fun bluetoothIsOff(adapterState: Int): Boolean =
    adapterState == BluetoothAdapter.STATE_OFF || adapterState == BluetoothAdapter.STATE_TURNING_OFF

/** Reads an adapter state as "up, and usable". */
internal fun bluetoothIsOn(adapterState: Int): Boolean = adapterState == BluetoothAdapter.STATE_ON

/** The adapter as this screen needs it: what to SAY and whether it is safe to ACT. */
internal data class BluetoothRadio(val off: Boolean, val on: Boolean)

/** The adapter's state RIGHT NOW, or "not off" when this phone has no adapter at all. */
internal fun Context.radioNow(): BluetoothRadio {
    // No adapter at all reads as neither off nor on: a device with no Bluetooth cannot have had a BLE
    // session, and claiming the user switched off a radio that does not exist would be the one wrong thing
    // to say — while "on" would invite building a peripheral on nothing.
    val adapter = getSystemService(BluetoothManager::class.java)?.adapter
        ?: return BluetoothRadio(off = false, on = false)
    // isEnabled is true only at STATE_ON, so this reads the same three-way split the broadcast does.
    val enabled = adapter.isEnabled
    return BluetoothRadio(off = !enabled, on = enabled)
}

/** The adapter's state as a flow: [radioNow] once the receiver is registered, then every ACTION_STATE_CHANGED
 * edge. ONE receiver for both flags, so they never disagree about which edge arrived first. */
internal fun Context.bluetoothRadio(): Flow<BluetoothRadio> = callbackFlow {
    val context = applicationContext
    val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action != BluetoothAdapter.ACTION_STATE_CHANGED) return
            val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
            trySend(BluetoothRadio(off = bluetoothIsOff(state), on = bluetoothIsOn(state)))
        }
    }
    ContextCompat.registerReceiver(
        context,
        receiver,
        IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
        ContextCompat.RECEIVER_NOT_EXPORTED,
    )
    // Read AFTER registering: the radio can go off in the gap between a first read and the registration, and that
    // broadcast is the one a screen most needs and would otherwise be the one it missed.
    trySend(context.radioNow())
    awaitClose { runCatching { context.unregisterReceiver(receiver) } }
}

/** Whether this phone could advertise the service right now, and if not, why. */
internal enum class RadioReadiness { USABLE, ABSENT, OFF, NO_ADVERTISER }

/** The radio probe. The advertiser is read last: its handle is null while the radio is off, and a radio that is
 * only switched off must not be reported as one that cannot advertise. */
@SuppressLint("MissingPermission")
internal fun Context.radioReadiness(): RadioReadiness {
    val adapter = getSystemService(BluetoothManager::class.java)?.adapter ?: return RadioReadiness.ABSENT
    if (!adapter.isEnabled) return RadioReadiness.OFF
    if (adapter.bluetoothLeAdvertiser == null) return RadioReadiness.NO_ADVERTISER
    return RadioReadiness.USABLE
}
