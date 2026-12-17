package app.airnox.vault.chain

/** A verified token: its network's chain key, its contract as the dictionary spells it, its symbol and its scale. */
data class TokenName(val chainKey: String, val contract: String, val symbol: String, val decimals: Int)

/** The verified tokens ([PINNED_TOKENS], generated from `data/tokens.json`) by network and contract. Display only:
 * it names an amount the device already derived and says nothing about whether a contract is trusted. */
object TokenNames {
    private val byKey: Map<Pair<String, String>, TokenName> by lazy {
        PINNED_TOKENS.associateBy { it.chainKey to keyOf(it.chainKey, it.contract) }
    }

    /** The token whose contract is [contract] on [chainKey]'s network, else null. */
    fun of(chainKey: String, contract: String): TokenName? = byKey[chainKey to keyOf(chainKey, contract)]

    private fun keyOf(chainKey: String, contract: String): String =
        if (chainKey.startsWith(EVM_PREFIX)) contract.lowercase() else contract

    private const val EVM_PREFIX = "nt:evm:"
}
