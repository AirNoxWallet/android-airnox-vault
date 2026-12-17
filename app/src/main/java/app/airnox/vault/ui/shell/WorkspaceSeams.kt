package app.airnox.vault.ui.shell

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/** What the host gives every XML workspace screen's frame, as flows: the chrome (null offers no navigation), the
 * device's one-word status, and the names of the wallets the last sync could not send because their seed was not
 * open on this phone. */
interface WorkspaceSeams {
    val chrome: Flow<ShellChrome?>
    val deviceStatus: Flow<DeviceStatus>
    val lockedWallets: Flow<List<String>>
}

/** Dresses this frame from [seams] while [owner] is at least started; a screen calls it once from its view's
 * creation with its view's lifecycle. */
fun WorkspaceScaffoldLayout.dressFrom(seams: WorkspaceSeams, owner: LifecycleOwner) {
    owner.lifecycleScope.launch {
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            launch { seams.chrome.collect { chrome = it } }
            launch { seams.deviceStatus.collect { deviceStatus = it } }
            launch { seams.lockedWallets.collect { lockedWallets = it } }
        }
    }
}
