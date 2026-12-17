package app.airnox.vault.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import app.airnox.vault.data.QrFrameTime
import app.airnox.vault.data.settingsRepository

/** The stored frame time ([QrFrameTime], Settings → SCANNING) for the optical flow this screen runs. */
@Composable
fun rememberQrFrameMs(): Long {
    val context = LocalContext.current
    val settings = remember(context) { settingsRepository(context) }
    val frameMs by settings.qrFrameMs.collectAsState(initial = QrFrameTime.DEFAULT_MS)
    return frameMs
}
