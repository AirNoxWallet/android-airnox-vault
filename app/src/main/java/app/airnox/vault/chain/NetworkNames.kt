package app.airnox.vault.chain

import app.airnox.vault.text.ProtocolText

/** The network names ([PINNED_NETWORK_NAMES], generated from `data/networks.json`) by family and chain id. Names
 * are labels only: nothing may branch on one. */
object NetworkNames {
    /** What [display] shows for a string that is not a chain key. */
    const val NOT_A_CHAIN_KEY = "?"

    private val names: Map<Pair<String, String>, String> by lazy {
        buildMap {
            PINNED_NETWORK_NAMES.lineSequence().filter { it.isNotEmpty() }.forEach { line ->
                val (family, chainId, name) = line.split('\t')
                put(family to chainId, name)
            }
        }
    }

    /** How many networks the dictionary names. */
    val size: Int get() = names.size

    /** The dictionary's name of [chainKey]'s network, else null; [chainKey] is split as [display] splits it. */
    fun nameOf(chainKey: String): String? = split(chainKey)?.let { (nt, ci) -> names[nt to ci] }

    /** The label of [chainKey], a chain key or an address URN: the dictionary's name, else `<nt> / <ci>`. Anything
     * else is [NOT_A_CHAIN_KEY], so the input itself never comes back. */
    fun display(chainKey: String): String {
        val (nt, ci) = split(chainKey) ?: return NOT_A_CHAIN_KEY
        return names[nt to ci] ?: "$nt / $ci"
    }

    /** What a screen shows for [chainKey]: the dictionary's name as it is, anything else from [display] in a
     * left-to-right isolate, since `<nt> / <ci>` is a protocol spelling that a right-to-left line would reorder. */
    fun label(chainKey: String): String = nameOf(chainKey) ?: ProtocolText.of(display(chainKey))

    /** [label] for a place inside a sentence: the dictionary's name in a first-strong isolate, so a right-to-left
     * line keeps a name's own punctuation (a closing parenthesis) on its side; anything else isolated as [label]
     * isolates it. */
    fun inSentence(chainKey: String): String = nameOf(chainKey)?.let(ProtocolText::caption) ?: label(chainKey)

    /** The canonical key `nt:<nt>:ci:<ci>` [chainKey] is split into, as [display] splits it; null when it is not one. */
    fun keyOf(chainKey: String): String? = split(chainKey)?.let { (nt, ci) -> "nt:$nt:ci:$ci" }

    // The (nt, ci) pair of [chainKey], both halves dictionary ids, else null.
    private fun split(chainKey: String): Pair<String, String>? =
        (canonical(chainKey) ?: byMarkers(chainKey))?.takeIf { (nt, ci) -> isId(nt) && isId(ci) }

    // The pair of a key in mhda's canonical form `nt:<nt>:ci:<ci>` with a registered `nt` and a chain id of URN
    // characters only, ASCII whitespace around it tolerated as mhda tolerates it; null for anything else.
    private fun canonical(chainKey: String): Pair<String, String>? {
        val parts = chainKey.trim { it in ASCII_SPACE }.split(':')
        if (parts.size != 4 || parts[0] != "nt" || parts[2] != "ci" || parts[1] !in MHDA_NETWORKS ||
            !parts[3].all(::isUrnChar)
        ) {
            return null
        }
        return parts[1] to parts[3]
    }

    private fun byMarkers(key: String): Pair<String, String>? {
        var ntAt = key.indexOf("nt:")
        while (ntAt > 0 && key[ntAt - 1] != ':') ntAt = key.indexOf("nt:", ntAt + 1)
        if (ntAt < 0) return null
        val ntBegin = ntAt + 3
        val ntEnd = key.indexOf(':', ntBegin)
        if (ntEnd <= ntBegin) return null
        val ciAt = key.indexOf(":ci:", ntEnd)
        if (ciAt < 0) return null
        val ciBegin = ciAt + 4
        val ciEnd = key.indexOf(':', ciBegin).let { if (it < 0) key.length else it }
        if (ciEnd == ciBegin) return null
        return key.substring(ntBegin, ntEnd) to key.substring(ciBegin, ciEnd)
    }

    // A family or a chain id the dictionaries may carry: 1 to 64 printable ASCII characters, none of ':', '?' or '#'.
    private fun isId(text: String): Boolean =
        text.length in 1..64 && text.all { it in '!'..'~' && it != ':' && it != '?' && it != '#' }

    // A character mhda takes in a URN value: an ASCII letter or digit, or one of RFC 8141's NSS punctuation.
    private fun isUrnChar(c: Char): Boolean =
        c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in "-._~!$&'()*+,;=@/"

    private const val ASCII_SPACE = " \t\n\u000B\u000C\r"

    // The network types mhda registers; a key in canonical form with any other `nt` is split by its markers.
    private val MHDA_NETWORKS = setOf(
        "bitcoin", "evm", "avalanche", "tron", "cosmos", "solana", "xrpl", "stellar", "near", "aptos", "sui", "cardano",
        "algorand", "ton",
    )
}
