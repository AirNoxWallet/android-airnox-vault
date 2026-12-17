package app.airnox.vault.ui.address

/** What the address section shows for the active wallet, as one value. Pages, refusals and the deriving set are
 * keyed by [pageKey]. */
data class AddressState(
    val step: AddressStep = AddressStep.Chains,
    val tree: WalletTree,
    val unlocked: Boolean,
    val unlocking: Boolean = false,
    val counts: Map<String, Int> = emptyMap(),
    val uncounted: Set<String> = emptySet(),
    val pages: Map<String, List<AddressEntry>> = emptyMap(),
    val declined: Map<String, DerivedPage.Declined> = emptyMap(),
    val generating: Set<String> = emptySet(),
    val labels: Map<String, Label> = emptyMap(),
    val qrShown: Boolean = false,
) {
    val walletName: String get() = tree.walletName

    /** Whether any derived page holds a hidden address: the filter is offered only then. */
    val hasHidden: Boolean get() = pages.values.any { page -> page.any { it.hidden } }

    /** The chain's recorded count; null while the store has not been read, which is not zero. */
    fun countFor(spec: ChainSpec): Int? = counts[spec.key]

    /** Whether the chain's count could not be read; a count read since is what shows. */
    fun countFailed(spec: ChainSpec): Boolean = spec.key in uncounted

    fun isGenerating(spec: ChainSpec): Boolean = pageKey(spec, AddressBranch.EXTERNAL) in generating

    /** Why this branch shows nothing, in the form the screen turns into a sentence; null when it did not. */
    fun declinedIn(spec: ChainSpec, branch: AddressBranch): DerivedPage.Declined? = declined[pageKey(spec, branch)]

    fun addressesFor(spec: ChainSpec, branch: AddressBranch, showHidden: Boolean): List<AddressEntry> {
        val all = pages[pageKey(spec, branch)].orEmpty()
        return if (showHidden) all else all.filter { !it.hidden }
    }

    /** True when the branch's page HAS entries but every one is hidden and filtered out: "all hidden" sends the
     * person to the filter, which "nothing derived" must never do. */
    fun allHiddenIn(spec: ChainSpec, branch: AddressBranch, showHidden: Boolean): Boolean {
        if (showHidden) return false
        val all = pages[pageKey(spec, branch)].orEmpty()
        return all.isNotEmpty() && all.all { it.hidden }
    }

    fun labelName(id: String?): String? = id?.let { labels[it]?.name }
    fun labelColor(id: String?): String? = id?.let { labels[it]?.color }

    companion object {
        /** The key of one chain's branch in [pages], [declined] and [generating]. */
        fun pageKey(spec: ChainSpec, branch: AddressBranch): String = "${spec.key}|${branch.name}"
    }
}
