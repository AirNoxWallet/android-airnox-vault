package app.airnox.vault.ui.wallets

import app.airnox.vault.text.UiMessage

/** A device wallet as shown on the Wallets screen. Identity only — NO balances. */
data class ManagedWallet(
    val id: String,
    val name: String,
    val fingerprint: String,
    val seedMode: String,
    val canonEpoch: Int,
    val bundleVersion: Int,
    // Whether its seed is open on this phone now: an unlock opens every hot wallet, and a desktop gets none of a
    // locked wallet's addresses. The production directory always reads it; the default serves test fixtures.
    val seedOpen: Boolean = true,
    // A cold wallet stays sealed at the app unlock and opens only by its own Unlock.
    val cold: Boolean = false,
)

/** What this device can currently say about which desktops hold each wallet in their ACL. */
sealed interface Sharing {
    data object Loading : Sharing

    data class Unavailable(val reason: UiMessage) : Sharing

    data class Loaded(val byWallet: Map<String, List<SharedDesktop>>) : Sharing {
        /** The desktops that hold [walletId] — empty is a real answer here, not an absence of one. */
        fun desktopsFor(walletId: String): List<SharedDesktop> = byWallet[walletId].orEmpty()
    }
}

/** A desktop that may read a wallet, as this screen names it. */
data class SharedDesktop(val name: String, val peerId: String)

sealed interface WalletsStep {
    data object List : WalletsStep
    data class Detail(val walletId: String) : WalletsStep
}

/** A modal standing over whichever step is showing. */
sealed interface WalletDialog {
    val walletId: String

    data class Rename(override val walletId: String) : WalletDialog

    data class Delete(override val walletId: String) : WalletDialog
}
