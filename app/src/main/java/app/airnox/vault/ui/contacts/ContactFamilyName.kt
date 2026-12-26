package app.airnox.vault.ui.contacts

import androidx.annotation.StringRes
import app.airnox.vault.R
import app.airnox.vault.chain.NetworkType

/** The name of the address family [chainKey] (`nt:<net>:ci:<id>`) belongs to, as a string resource; null for a key that
 * names no network of this app. The names are the networks' own spellings, the same in every language. */
@StringRes
fun contactFamilyName(chainKey: String): Int? = when (NetworkType.ofChainKey(chainKey)) {
    NetworkType.BITCOIN -> R.string.contacts_family_bitcoin
    NetworkType.EVM -> R.string.contacts_family_evm
    NetworkType.TRON -> R.string.contacts_family_tron
    NetworkType.TON -> R.string.contacts_family_ton
    NetworkType.SOLANA -> R.string.contacts_family_solana
    NetworkType.SUI -> R.string.contacts_family_sui
    null -> null
}
