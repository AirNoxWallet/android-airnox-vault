package app.airnox.vault.ui.shell

import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import app.airnox.vault.transport.bluetoothRadio
import app.airnox.vault.transport.radioNow
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart

/** The device facts the workspace's top bar reads, hoisted out of the screens that produce them: process-scoped
 * state flows, as [app.airnox.vault.device.DeviceCoordinatorHolder] holds the fingerprint, because the producer is
 * a responder that may run BELOW the navigation and the consumer whatever tab is up, with nothing shared. */
object DeviceStatusHolder {

    private val advertisingNow = MutableStateFlow(false)
    private val connectedNow = MutableStateFlow(false)
    private val pairingNow = MutableStateFlow(false)

    /** The BLE peripheral is advertising this phone's window. */
    val advertising: Boolean get() = advertisingNow.value
    val advertisingState: StateFlow<Boolean> = advertisingNow.asStateFlow()

    /** A desktop central is connected to it. */
    val centralConnected: Boolean get() = connectedNow.value
    val centralConnectedState: StateFlow<Boolean> = connectedNow.asStateFlow()

    /** A pairing is live on the link — a handshake, a SAS compare, an ACL grant. */
    val pairing: Boolean get() = pairingNow.value
    val pairingState: StateFlow<Boolean> = pairingNow.asStateFlow()

    /** When the session last SERVED a desktop request, on the monotonic clock; 0 = never. */
    @Volatile
    var lastServedAtMs: Long = 0L
        private set

    fun reportAdvertising(value: Boolean) { advertisingNow.value = value }

    fun reportCentralConnected(value: Boolean) { connectedNow.value = value }

    fun reportPairing(value: Boolean) { pairingNow.value = value }

    /** Called from the frame pump when it actually consumed something. */
    fun markServed() { lastServedAtMs = SystemClock.elapsedRealtime() }

    /** Whether the session served a request within [windowMs] of now. */
    fun servedWithin(windowMs: Long): Boolean {
        val last = lastServedAtMs
        return last != 0L && SystemClock.elapsedRealtime() - last < windowMs
    }

    /** Drop every session fact. The responder's dispose calls this; a pairing clears its own flag. */
    fun clearSession() {
        advertisingNow.value = false
        connectedNow.value = false
        lastServedAtMs = 0L
    }

    /** The status for the bar, from these facts and [radioOff]; see [deviceStatusFlow]. */
    fun status(radioOff: Flow<Boolean>): Flow<DeviceStatus> = deviceStatusFlow(
        radioOff = radioOff,
        advertising = advertisingState,
        centralConnected = centralConnectedState,
        pairing = pairingState,
        servedRecently = { servedWithin(SERVING_WINDOW_MS) },
        pollMs = SERVING_POLL_MS,
    )

    /** How long after a served request the device still reads as syncing. */
    const val SERVING_WINDOW_MS: Long = 3_000L

    /** How often the status samples [lastServedAtMs] while a desktop is connected. */
    const val SERVING_POLL_MS: Long = 1_000L
}

/** The status the facts add up to ([deviceStatusOf]), as they move. [servedRecently] is sampled every [pollMs] and
 * only while a desktop is connected: a ticker that ran on every tab would wake the app once a second to re-decide
 * "idle". */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun deviceStatusFlow(
    radioOff: Flow<Boolean>,
    advertising: Flow<Boolean>,
    centralConnected: Flow<Boolean>,
    pairing: Flow<Boolean>,
    servedRecently: () -> Boolean,
    pollMs: Long,
): Flow<DeviceStatus> {
    val served = centralConnected.distinctUntilChanged().flatMapLatest { connected ->
        if (!connected) {
            flowOf(false)
        } else {
            flow {
                while (true) {
                    emit(servedRecently())
                    delay(pollMs)
                }
            }
        }
    }
    return combine(radioOff, advertising, centralConnected, served, pairing) { off, adv, connected, recently, pair ->
        deviceStatusOf(off, adv, connected, recently, pair)
    }.distinctUntilChanged()
}

/** The status for the bar: the facts as they stand when collected, then as they move. */
internal fun deviceStatusFlow(context: Context): Flow<DeviceStatus> {
    val app = context.applicationContext
    return DeviceStatusHolder.status(app.bluetoothRadio().map { it.off })
        .onStart { emit(deviceStatusNow(app)) }
        .distinctUntilChanged()
}

/** The status the facts add up to at this moment, the radio read at once. */
private fun deviceStatusNow(context: Context): DeviceStatus = deviceStatusOf(
    bluetoothOff = context.radioNow().off,
    advertising = DeviceStatusHolder.advertising,
    centralConnected = DeviceStatusHolder.centralConnected,
    servedRecently = false,
    pairing = DeviceStatusHolder.pairing,
)

/** [deviceStatusFlow] for the life of the calling composition, its first value read at once. */
@Composable
internal fun rememberDeviceStatus(): DeviceStatus {
    val context = LocalContext.current.applicationContext
    val status = remember(context) { deviceStatusFlow(context) }
    val first = remember(context) { deviceStatusNow(context) }
    return status.collectAsState(initial = first).value
}
