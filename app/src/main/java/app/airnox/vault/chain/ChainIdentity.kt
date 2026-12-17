package app.airnox.vault.chain

/** Canonical chain-identity vocabulary shared across surfaces (address derivation, the device-canonical
 * networks/tokens/whitelist views, ...). */

/** mhda network types (the exact wire tokens, per extern/mhda network_type). Only the families this app targets
 * are listed; the token is what appears in `nt:<token>` and the chain key. */
enum class NetworkType(val token: String) {
    BITCOIN("bitcoin"),
    EVM("evm"),
    TRON("tron"),
    SOLANA("solana"),
    SUI("sui"),
    TON("ton"),
    ;

    companion object {
        /** The network a canonical chain key `nt:<net>:ci:<id>` names, or null for a key of any other shape or a
         * network this app does not target. The key is the one the device parsed for itself (a request's URN, a
         * derived address's chain), so this is a lookup, never an inference from an address string. */
        fun ofChainKey(chainKey: String): NetworkType? = entries.firstOrNull { network ->
            val prefix = "nt:${network.token}:ci:"
            chainKey.length > prefix.length && chainKey.startsWith(prefix)
        }
    }
}

/** mhda derivation types (path-shape schemes). */
enum class DerivationType(val token: String) {
    ROOT("root"),
    BIP44("bip44"),
    BIP84("bip84"),
    BIP86("bip86"),
    SLIP10("slip10"),
}

/** Chain identity = (network, chainId). [key] is the canonical mhda chain key `nt:<net>:ci:<id>`. */
data class Chain(val network: NetworkType, val chainId: String) {
    fun key(): String = "nt:${network.token}:ci:$chainId"
}
