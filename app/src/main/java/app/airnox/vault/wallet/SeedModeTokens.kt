package app.airnox.vault.wallet

import app.airnox.vault.transport.ServedWallet

/** The core's seed-mode TOKEN for a wallet's stored LABEL — the two spellings of one fact. The vault stores what
 * onboarding wrote ("BIP-39", "TON mnemonic", "Raw HD seed"); the WALLET_LIST wire carries the core's tokens
 * ("bip39", "ton_mnemonic", "raw_hd_seed"). */
object SeedModeTokens {

    /** The core token for [storedSpelling], or null for a label this build never writes. */
    fun coreToken(storedSpelling: String): String? = when (storedSpelling) {
        "BIP-39" -> "bip39"
        "TON mnemonic" -> "ton_mnemonic"
        "Raw HD seed" -> "raw_hd_seed"
        else -> null
    }

    /** The registry a session opens with: every held wallet, open or not, with its name cleaned
     * ([WalletNames.clean]). A wallet whose seed mode has no name on the wire is left out: a desktop would refuse
     * the whole list. */
    fun servedWallets(wallets: List<DeviceWallet>): List<ServedWallet> =
        wallets.mapNotNull { wallet ->
            coreToken(wallet.seedModeLabel)?.let { ServedWallet(wallet.id, it, WalletNames.clean(wallet.name)) }
        }
}
