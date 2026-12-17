package app.airnox.vault.ui.components

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.airnox.vault.R
import app.airnox.vault.data.settingsRepository
import app.airnox.vault.transport.QrBacking
import app.airnox.vault.ui.theme.Dimens
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** The stored [QrBacking] as one process-wide [StateFlow]. Until the store has answered it is [QrBacking.WHITE],
 * the default. */
internal object QrBackingState {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile
    private var state: StateFlow<QrBacking>? = null

    fun of(context: Context): StateFlow<QrBacking> = state ?: synchronized(this) {
        state ?: settingsRepository(context).qrBacking
            .stateIn(scope, SharingStarted.Eagerly, QrBacking.WHITE)
            .also { state = it }
    }
}

/** The stored [QrBacking] for whatever symbol this screen is about to draw. */
@Composable
fun rememberQrBacking(): QrBacking {
    val context = LocalContext.current
    val backing by remember(context) { QrBackingState.of(context) }.collectAsState()
    return backing
}

/** A three-step picker for the field brightness, placed next to a symbol that is being shown. Next to the symbol
 * on purpose: the only way to know which step works is to watch the other device try to read it, and that happens
 * here, not in a settings screen the user would have to leave the transfer to reach. */
@Composable
fun QrBackingPicker(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val settings = remember(context) { settingsRepository(context) }
    val scope = rememberCoroutineScope()
    val selected = rememberQrBacking()

    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(Dimens.listGap),
    ) {
        QrBacking.entries.forEach { candidate ->
            SelectableChip(stringResource(candidate.label), candidate == selected) {
                scope.launch { settings.setQrBacking(candidate) }
            }
        }
    }
}

/** The brightness row under every code shown to the desktop's camera: what to do when the desktop cannot read it,
 * and the [QrBackingPicker] that does it. */
@Composable
fun QrBackingRow(modifier: Modifier = Modifier) {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Dimens.listGap)) {
        BodyText(stringResource(R.string.components_qr_backing_hint))
        QrBackingPicker()
    }
}
