package app.airnox.vault.ui.pairing

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import app.airnox.vault.R
import app.airnox.vault.ui.components.HelpTopic
import app.airnox.vault.ui.components.HintCard
import app.airnox.vault.ui.components.LowEmphasisButton
import app.airnox.vault.ui.components.NoticeTone
import app.airnox.vault.ui.components.PrimaryButton
import app.airnox.vault.ui.components.ScreenScaffold

/** The BLE PERIPHERAL runtime permissions (API 31+): a device that advertises the SAP service and runs a GATT
 * server needs BLUETOOTH_ADVERTISE + BLUETOOTH_CONNECT. It never SCANS and derives no location, so neither
 * BLUETOOTH_SCAN nor a location permission is requested — the smallest set the role needs. */
internal val BLE_PERMISSIONS: Array<String> =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        arrayOf(Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT)
    } else {
        emptyArray()
    }

internal fun Context.hasBluetoothPermissions(): Boolean =
    BLE_PERMISSIONS.all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }

/** Whether a permission is held, for a caller that only WATCHES the answer: the host's arming decision, which
 * decides whether this phone is findable at all ([BluetoothPermissionGate] asks; this reads). */
internal class PermissionOnResume(
    private val read: () -> Boolean,
    private val onRead: (Boolean) -> Unit,
) : LifecycleEventObserver {
    init {
        onRead(read())
    }

    override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
        if (event == Lifecycle.Event.ON_RESUME) onRead(read())
    }
}

/** Renders [content] once the BLE permissions are held, and asks for them otherwise, at the point of use. A
 * refusal is a state, not an error loop; the grant is read again on resume. */
@Composable
internal fun BluetoothPermissionGate(
    @StringRes title: Int,
    @StringRes exit: Int,
    onExit: () -> Unit,
    help: HelpTopic? = null,
    visible: Boolean = true,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val held = LocalBluetoothPermissionsHeld.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var granted by remember { mutableStateOf(held(context)) }
    var refused by remember { mutableStateOf(false) }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        granted = result.values.all { it }
        refused = !granted
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                granted = held(context)
                if (granted) refused = false
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    if (granted) {
        content()
        return
    }

    if (!visible) return
    ScreenScaffold(
        title = stringResource(title),
        onBack = onExit,
        help = help,
        footer = { LowEmphasisButton(stringResource(exit), onExit, Modifier.align(Alignment.CenterHorizontally)) },
    ) {
        if (refused) {
            HintCard(
                text = stringResource(R.string.pairing_bluetooth_refused),
                tone = NoticeTone.Warning,
            )
        } else {
            HintCard(text = stringResource(R.string.pairing_bluetooth_rationale))
            PrimaryButton(
                text = stringResource(R.string.pairing_bluetooth_allow),
                onClick = { launcher.launch(BLE_PERMISSIONS) },
            )
        }
    }
}
