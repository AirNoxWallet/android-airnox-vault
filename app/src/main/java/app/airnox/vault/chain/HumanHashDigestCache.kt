package app.airnox.vault.chain

import io.github.censync.hh.BaseDigest

/** The last few base digests, keyed on the whole canonical input, its kind included: the same bytes read as binary
 * and as text are different pictures. Thread-safe. */
internal class HumanHashDigestCache(private val capacity: Int) {

    init {
        require(capacity > 0) { "a cache holds at least one digest" }
    }

    private val entries = object : LinkedHashMap<HumanHashInput.Canonical, BaseDigest>(capacity, LOAD_FACTOR, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<HumanHashInput.Canonical, BaseDigest>?): Boolean =
            size > capacity
    }

    /** The digest of [input]: from the cache, or computed by [compute] outside the lock and then kept. */
    fun get(input: HumanHashInput.Canonical, compute: (HumanHashInput.Canonical) -> BaseDigest): BaseDigest {
        synchronized(entries) { entries[input] }?.let { return it }
        val digest = compute(input)
        synchronized(entries) { entries[input] = digest }
        return digest
    }

    /** How many digests are held; for tests. */
    val size: Int get() = synchronized(entries) { entries.size }

    private companion object {
        const val LOAD_FACTOR = 0.75f
    }
}
