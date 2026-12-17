package app.airnox.vault.device

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.airnox.vault.wallet.DeviceWallet

/** The wallets the last session refused as locked: granted to that desktop and held here, but with their seed
 * closed. Whether one is still locked is the reader's question. */
object LockedWalletAsks {
    var walletIds: Set<String> by mutableStateOf(emptySet())
        private set

    /** A new session: what the last one could not send is no longer this sync's news. */
    fun beginSession() {
        walletIds = emptySet()
    }

    /** Adds the wallets a pump answered wallet_locked for. */
    fun note(ids: Collection<String>) {
        if (ids.isNotEmpty()) walletIds = walletIds + ids
    }

    /** Of [held], in its order, the wallets the last session asked for that [isOpen] still calls locked. */
    fun stillLocked(held: List<DeviceWallet>, isOpen: (String) -> Boolean): List<DeviceWallet> {
        val asked = walletIds
        return if (asked.isEmpty()) emptyList() else held.filter { it.id in asked && !isOpen(it.id) }
    }
}
