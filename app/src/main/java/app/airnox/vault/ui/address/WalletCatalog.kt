package app.airnox.vault.ui.address

import app.airnox.vault.wallet.WalletStore

/** A wallet the device holds, as shown in the address-home switcher. Only identity (id + display name) is needed
 * here; the ACL / seed-mode view of the same wallets lives on the pairing side (WalletRegistry). Both are fed by
 * the single on-device wallet store, so they never diverge. */
data class WalletRef(val id: String, val name: String)

/** Enumerates the device's wallets and hands out a per-wallet [AddressService]. */
interface WalletCatalog {
    fun wallets(): List<WalletRef>
    fun service(walletId: String): AddressService

    /** The wallet's METADATA store — what the device remembers about its addresses, as opposed to what it can
     * re-derive. The controller needs it directly (for the label registry and for how many addresses have been
     * generated), not only through the service. */
    fun meta(walletId: String): AddressMetaStore = NoAddressMeta
}

/** The address-home catalog: projects the shared [WalletStore] and hands out a [SessionAddressService] per wallet,
 * backed by the unlocked native [WalletSession] that the unlock/onboarding flow opened. The wallet identities are
 * the one on-device store, so the switcher never diverges from the wallets manager or the pairing ACL. */
class SessionWalletCatalog : WalletCatalog {
    override fun wallets(): List<WalletRef> =
        WalletStore.wallets.map { WalletRef(it.id, it.name) }

    override fun service(walletId: String): AddressService {
        val wallet = requireNotNull(WalletStore.wallets.firstOrNull { it.id == walletId }) {
            "unknown wallet id: $walletId"
        }
        return SessionAddressService(wallet.id, wallet.name, meta = AddressMetaStores.of(wallet.id))
    }

    override fun meta(walletId: String): AddressMetaStore = AddressMetaStores.of(walletId)
}
