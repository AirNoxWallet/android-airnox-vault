package app.airnox.vault.ui.session

import app.airnox.vault.data.QrFrameTime
import app.airnox.vault.device.SessionParams
import kotlinx.coroutines.delay

/** The tick loop of an OPTICAL flow — the QR pairing's and the QR session responder's: one [step] per frame of the
 * animated code this phone shows, until a step says the flow is over. */
internal suspend fun opticalTickLoop(
    frameMs: () -> Long,
    pause: suspend (Long) -> Unit = { delay(it) },
    step: suspend () -> Boolean,
) {
    while (!step()) {
        pause(QrFrameTime.clamp(frameMs()))
    }
}
