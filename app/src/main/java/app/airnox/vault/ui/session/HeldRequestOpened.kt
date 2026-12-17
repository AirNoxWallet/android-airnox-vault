package app.airnox.vault.ui.session

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState

/** When the person opened the held request [token]: the first moment its screen is composed while the host is
 * resumed; null until then. A request that arrives while the app is away must not spend its window unseen. */
@Composable
internal fun rememberHeldRequestOpenedAt(token: Long, nowMs: () -> Long): Long? {
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val resumed = lifecycleState.isAtLeast(Lifecycle.State.RESUMED)
    var openedAtMs by rememberSaveable(token) { mutableStateOf<Long?>(null) }
    LaunchedEffect(token, resumed) {
        if (resumed && openedAtMs == null) openedAtMs = nowMs()
    }
    return openedAtMs
}
