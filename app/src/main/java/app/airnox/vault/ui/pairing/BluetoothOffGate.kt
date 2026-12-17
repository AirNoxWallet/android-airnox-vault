package app.airnox.vault.ui.pairing

import android.bluetooth.BluetoothAdapter
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import app.airnox.vault.R
import app.airnox.vault.diag.Log
import app.airnox.vault.transport.BluetoothRadio
import app.airnox.vault.transport.RadioReadiness
import app.airnox.vault.ui.components.PrimaryButton

// "Enable Bluetooth" on every screen that needs the radio: the system's own dialog, offered only while the radio is
// off.

/** "Enable Bluetooth": the button, on every screen that has it. A constant so the copy tests read the same string. */
@StringRes
internal val ENABLE_BLUETOOTH: Int = R.string.bluetooth_enable

/** Where a press of "Enable Bluetooth" goes. */
internal enum class EnableRoute {
    /** The permissions the enable request needs are not held yet: ask for them first. */
    ASK_PERMISSIONS,

    /** The system's own dialog, `ACTION_REQUEST_ENABLE`. */
    REQUEST_ENABLE,

    /** The system Bluetooth settings, where the radio can be switched on without the permission. */
    OPEN_SETTINGS,
}

/** Which radio states a screen offers "Enable Bluetooth" for, what it hides meanwhile, and where a press goes. */
internal object BluetoothOffRule {

    /** Only a radio that is switched OFF. */
    fun offersEnable(radio: RadioReadiness): Boolean = radio == RadioReadiness.OFF

    /** Whether the screen's own actions — "Scan again" on the scan screen — are shown. Never beside the button:
     * two ways forward where only one can work is how the wrong one gets pressed, and "Scan again" with the radio
     * still off lands on the same refusal. */
    fun showsScreenActions(radio: RadioReadiness): Boolean = !offersEnable(radio)

    /** A press: the system's dialog when it may be asked for (API 31+ needs BLUETOOTH_CONNECT), else the permissions. */
    fun onPress(permissionsHeld: Boolean): EnableRoute =
        if (permissionsHeld) EnableRoute.REQUEST_ENABLE else EnableRoute.ASK_PERMISSIONS

    /** The permission dialog's answer. Everything granted leads to the enable request; anything else, an
     * interrupted request included, leads to the system Bluetooth settings. */
    fun afterPermissionAnswer(granted: Map<String, Boolean>): EnableRoute =
        if (granted.isNotEmpty() && granted.values.all { it }) EnableRoute.REQUEST_ENABLE else EnableRoute.OPEN_SETTINGS
}

/** The radio as a screen that needs it sees it. The adapter is believed, never the enable request's result code,
 * because the user can switch the radio on elsewhere. */
internal class BluetoothOffGateState(
    private val probe: () -> RadioReadiness,
    private val log: (String) -> Unit,
) : LifecycleEventObserver {

    var readiness by mutableStateOf(probe())
        private set

    /** A RESUME is the screen coming back: the dialog closed, a return from Settings, the window regained. */
    override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
        if (event == Lifecycle.Event.ON_RESUME) recheck("resume")
    }

    /** Listen to [lifecycle] until the returned function is called. */
    fun attach(lifecycle: Lifecycle): () -> Unit {
        lifecycle.addObserver(this)
        return { lifecycle.removeObserver(this) }
    }

    /** The system's enable request came back, whatever it says. */
    fun enableRequestAnswered(resultCode: Int) = recheck("the enable request's answer ($resultCode)")

    /** The radio's own broadcast moved: the quick-settings toggle, which never leaves the screen. */
    fun radioChanged() = recheck("a radio change")

    /** Back from the system Bluetooth settings. The resume that comes with it reads the radio too. */
    fun settingsReturned() = recheck("a return from the Bluetooth settings")

    /** The request could not be made at all; the button stays, and the adapter is read in case it moved anyway. */
    fun enableRequestNotMade(why: String) = recheck("an enable request that could not be made ($why)")

    private fun recheck(why: String) {
        val now = probe()
        if (now != readiness) log("bluetooth gate: $readiness -> $now on $why")
        readiness = now
    }
}

private const val TAG = "BluetoothOffGate"

/** The gate for the calling screen, read again on resume, on every value [radio] publishes, and on the enable
 * request's answer. */
@Composable
internal fun rememberBluetoothOffGate(radio: BluetoothRadio = rememberBluetoothRadio()): BluetoothOffGateState {
    val context = LocalContext.current.applicationContext
    val probe by rememberUpdatedState(LocalRadioProbe.current)
    val gate = remember { BluetoothOffGateState(probe = { probe(context) }, log = { Log.i(TAG, it) }) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(gate, lifecycleOwner) {
        val detach = gate.attach(lifecycleOwner.lifecycle)
        onDispose { detach() }
    }
    LaunchedEffect(gate, radio) { gate.radioChanged() }
    return gate
}

/** Whether the Bluetooth permissions are held, as [BluetoothPermissionGate] reads them and the button does — at
 * every press, so a grant made anywhere (the system settings included) is used by the next one. */
internal val LocalBluetoothPermissionsHeld = staticCompositionLocalOf<(Context) -> Boolean> { { it.hasBluetoothPermissions() } }

/** "Enable Bluetooth": asks the system to switch the radio on. Without the permission it asks for that first, and
 * a refusal leads to the system Bluetooth settings. */
@Composable
internal fun EnableBluetoothButton(gate: BluetoothOffGateState, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val permissionsHeld = LocalBluetoothPermissionsHeld.current
    val enable = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        gate.enableRequestAnswered(result.resultCode)
    }
    val settings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        gate.settingsReturned()
    }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        // Only two answers can follow a permission request: the request itself, or the settings page.
        if (BluetoothOffRule.afterPermissionAnswer(granted) == EnableRoute.REQUEST_ENABLE) {
            launchOrRecheck(enable, Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), gate)
        } else {
            launchOrRecheck(settings, Intent(Settings.ACTION_BLUETOOTH_SETTINGS), gate)
        }
    }
    PrimaryButton(
        stringResource(ENABLE_BLUETOOTH),
        {
            when (BluetoothOffRule.onPress(permissionsHeld(context))) {
                EnableRoute.REQUEST_ENABLE -> launchOrRecheck(enable, Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), gate)
                EnableRoute.ASK_PERMISSIONS -> permissions.launch(BLE_PERMISSIONS)
                EnableRoute.OPEN_SETTINGS -> launchOrRecheck(settings, Intent(Settings.ACTION_BLUETOOTH_SETTINGS), gate)
            }
        },
        modifier,
    )
}

private fun launchOrRecheck(
    launcher: ManagedActivityResultLauncher<Intent, ActivityResult>,
    intent: Intent,
    gate: BluetoothOffGateState,
) {
    try {
        launcher.launch(intent)
    } catch (e: ActivityNotFoundException) {
        // A build with nothing to answer it. Not ours to work around: the line above the button still says what is
        // wrong, and the toggle the user already knows still works.
        gate.enableRequestNotMade("${intent.action}: ${e.javaClass.simpleName}")
    }
}

/** A screen's own [content] while the radio is anything but off; while it is off, [offer] — which is handed the
 * button to place (by default the button alone). */
@Composable
internal fun BluetoothOffGate(
    gate: BluetoothOffGateState,
    offer: @Composable (enableButton: @Composable () -> Unit) -> Unit = { enableButton -> enableButton() },
    content: @Composable () -> Unit,
) {
    val radio = gate.readiness
    if (BluetoothOffRule.offersEnable(radio)) offer { EnableBluetoothButton(gate) }
    if (BluetoothOffRule.showsScreenActions(radio)) content()
}
