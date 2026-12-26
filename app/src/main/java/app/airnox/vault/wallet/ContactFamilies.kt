package app.airnox.vault.wallet

import app.airnox.vault.chain.Chain
import app.airnox.vault.chain.NetworkType

/** Reads a contact's family from its address. A contact has no network: its family is the first one whose address codec
 * decodes the address, and the entry stands for every network of that family. */
fun interface ContactFamilies {
    /** A chain of [address]'s family (`nt:<net>:ci:<id>`), or null for an address no family reads. Never throws. */
    fun chainKeyOf(address: String): String?
}

/** The device's families, asked of the core's codecs in the desktop's order (Bitcoin, EVM, TRON, TON, Solana, Sui), so
 * both sides name one family for an address two could read. Bitcoin's test network is asked too. Any thread. */
object DeviceContactFamilies : ContactFamilies {
    private val CANDIDATES: List<String> = listOf(
        Chain(NetworkType.BITCOIN, "bitcoin"),
        Chain(NetworkType.BITCOIN, "bitcoin_testnet"),
        Chain(NetworkType.EVM, "1"),
        Chain(NetworkType.TRON, "mainnet"),
        Chain(NetworkType.TON, "mainnet"),
        Chain(NetworkType.SOLANA, "mainnet"),
        Chain(NetworkType.SUI, "mainnet"),
    ).map { it.key() }

    override fun chainKeyOf(address: String): String? {
        val trimmed = address.trim()
        if (trimmed.isEmpty()) return null
        return runCatching { CANDIDATES.getOrNull(NativeContactBook.familyOf(trimmed, CANDIDATES)) }.getOrNull()
    }
}
