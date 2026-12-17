package app.airnox.vault.ui.address

import app.airnox.vault.chain.Chain
import app.airnox.vault.chain.DerivationType
import app.airnox.vault.chain.NetworkNames
import app.airnox.vault.chain.NetworkType
import app.airnox.vault.chain.PINNED_CHAIN_TICKERS
import app.airnox.vault.chain.PINNED_TEST_NETWORKS

/** The device's canonical per-wallet chain roster, the single source [SessionAddressService] projects, so
 * derivability is decided once. */
object DeviceChains {
    /** The canonical chain roster every wallet exposes — identity + derivability metadata only, no per-wallet
     * state (labels/pages/cold flags are the [AddressService] consumer's concern, not the roster's). */
    val ROSTER: List<ChainSpec> = listOf(
        named(Chain(NetworkType.BITCOIN, "bitcoin"), "BTC", DerivationType.BIP84, "m/84'/0'", hasChange = true, hasPubkey = true),
        named(Chain(NetworkType.EVM, "1"), "ETH", DerivationType.BIP44, "m/44'/60'", hasChange = false, hasPubkey = false),
        named(Chain(NetworkType.TRON, "mainnet"), "TRX", DerivationType.BIP44, "m/44'/195'", hasChange = false, hasPubkey = false),
        // SLIP-10 ed25519: derivable, but a page of them enumerates ACCOUNTS (Coordinate.ACCOUNT) — an
        // all-hardened path has no address level. Solana's pubkey is MANDATORY: ed25519 signatures carry no
        // recovery, so a desktop cannot verify a device-signed Solana transaction without it.
        named(Chain(NetworkType.SOLANA, "mainnet"), "SOL", DerivationType.SLIP10, "m/44'/501'", hasChange = false, hasPubkey = true),
        named(Chain(NetworkType.SUI, "mainnet"), "SUI", DerivationType.SLIP10, "m/44'/784'", hasChange = false, hasPubkey = true),
        // TON is SLIP-10 ed25519, `m/44'/607'/A'/0'/0'`, and its address also depends on the wallet contract (V3R2 or
        // V4R2): one key, one address per contract. A desktop names the contract its row holds; this device's own
        // list is V3R2's.
        named(Chain(NetworkType.TON, "mainnet"), "TON", DerivationType.SLIP10, "m/44'/607'", hasChange = false, hasPubkey = true),
    )

    /** The name a request's screen gives a chain, and whether to mark it as a test network. */
    data class ChainName(val title: String, val testnet: Boolean)

    /** The ticker of [chainKey]'s own coin, the one its fees are paid in; null for a chain the app does not know. */
    fun tickerOf(chainKey: String): String? =
        PINNED_CHAIN_TICKERS[chainKey] ?: ROSTER.firstOrNull { it.chain.key() == chainKey }?.ticker

    /** [chainKey]'s name ([NetworkNames.label]) and whether `data/chains.json` marks it as a test network. Only
     * that file marks one: a mainnet marked by mistake would read as play money. */
    fun nameOf(chainKey: String): ChainName =
        ChainName(NetworkNames.label(chainKey), testnet = NetworkNames.keyOf(chainKey)?.let { it in PINNED_TEST_NETWORKS } == true)

    // A derivable roster chain, titled by the network dictionary.
    private fun named(
        chain: Chain,
        ticker: String,
        derivationType: DerivationType,
        pathPrefix: String,
        hasChange: Boolean,
        hasPubkey: Boolean,
    ) = ChainSpec(
        chain, ticker, NetworkNames.label(chain.key()), derivationType, pathPrefix, hasChange, hasPubkey,
        derivable = true,
    )
}
