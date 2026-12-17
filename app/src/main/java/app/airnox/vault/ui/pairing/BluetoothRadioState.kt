package app.airnox.vault.ui.pairing

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import app.airnox.vault.transport.BluetoothRadio
import app.airnox.vault.transport.RadioReadiness
import app.airnox.vault.transport.bluetoothRadio
import app.airnox.vault.transport.radioNow
import app.airnox.vault.transport.radioReadiness

/** The radio for the life of the calling composition: [bluetoothRadio] collected, its receiver gone on dispose.
 * The first frame reads the adapter directly, so a screen never shows a radio it has not read. */
@Composable
internal fun rememberBluetoothRadio(): BluetoothRadio {
    val context = LocalContext.current.applicationContext
    val radio = remember(context) { context.bluetoothRadio() }
    val first = remember(context) { context.radioNow() }
    return radio.collectAsState(initial = first).value
}

/** The probe the screens read. */
internal val LocalRadioProbe = staticCompositionLocalOf<(Context) -> RadioReadiness> { { it.radioReadiness() } }
