package app.airnox.vault.wallet

/** Reads one labelled segment out of an mhda URN, `urn:mhda:nt:<net>:ci:<id>:dt:<dt>:dp:<path>:wi:<wallet>`, which
 * carries OPTIONAL segments between them when set (`aa`, `af`, `ap`, `as`, `wt`). A path holds '/' and '\'' but
 * never ':', so the split is exact. */
object MhdaUrn {

    /** The value of [label], or null when the URN does not carry that segment. */
    fun segment(urn: String, label: String): String? {
        val parts = urn.split(':')
        val at = parts.indexOf(label)
        return if (at >= 0 && at + 1 < parts.size) parts[at + 1] else null
    }

    /** The derivation path (`dp:`), or null for a family whose URN carries none. */
    fun path(urn: String): String? = segment(urn, "dp")
}
