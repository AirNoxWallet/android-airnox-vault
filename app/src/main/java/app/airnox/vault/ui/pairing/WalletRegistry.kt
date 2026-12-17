package app.airnox.vault.ui.pairing

import app.airnox.vault.wallet.WalletStore

/** Seam for the device's wallet list (the source of WALLET_LIST names) as the pairing side sees it. */
interface WalletRegistry {
    fun wallets(): List<WalletSummary>
}

/** The device's wallets, projected from the one on-device store, so the ACL grant can never name a wallet the device does not hold. */
class DeviceWalletRegistry : WalletRegistry {
    override fun wallets(): List<WalletSummary> =
        WalletStore.wallets.map { WalletSummary(it.id, it.name, it.seedModeLabel) }
}
