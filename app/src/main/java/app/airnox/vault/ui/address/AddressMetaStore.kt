package app.airnox.vault.ui.address

import app.airnox.vault.diag.Log
import app.airnox.vault.wallet.AddressMetaRepository
import app.airnox.vault.wallet.NativeAddressBook
import app.airnox.vault.wallet.SessionAddressBooks
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** One address the wallet has recorded: what it is, and — once derived — what it encodes to. */
data class RecordedAddress(val urn: String, val encoded: String)

/** What a wallet's address book can answer and be told: labels, hidden addresses and how many were generated.
 * Records are keyed by URN, and only the native library says which URN a coordinate is. */
interface AddressMetaStore {

    /** The addresses recorded on [chainKey] for [branch], in coordinate order from index 0. */
    suspend fun recorded(chainKey: String, branch: AddressBranch): List<RecordedAddress>

    /** How many addresses are recorded on [chainKey]'s EXTERNAL branch — the count a chain row shows. */
    suspend fun countFor(chainKey: String): Int

    /** Records the page a fresh wallet has on [chainKey] if nothing is recorded there yet, and answers the
     * resulting receiving count. The URNs come from the CORE with no encoded form (nothing is derived yet); an
     * empty `encoded` never overwrites a known one. */
    suspend fun seedIfEmpty(chainKey: String, receiving: Int, change: Int): Int

    /** Record that these addresses exist, and (when non-empty) what they encode to. */
    suspend fun record(entries: List<RecordedAddress>)

    /** The label and hidden flag for each of [urns] — one read for a page, not one per row. */
    suspend fun flagsFor(urns: List<String>): Map<String, AddressFlags>

    /** Every label the wallet has, for the registry the rows resolve their chips against. */
    suspend fun labels(): List<Label>

    /** Set or clear the label on [urn]. A non-null [name] FORKS a private per-address label rather than editing a
     * shared one in place; a null one clears ONLY this address's reference, never the label itself — removing a
     * label cascades it off every address that shares it. */
    suspend fun setLabel(urn: String, name: String?, color: String?)

    /** Hide or unhide [urn]. */
    suspend fun setHidden(urn: String, hidden: Boolean)

    companion object {
        /** A private label's id is this prefix and the URN of the one address it names. */
        const val PRIVATE_PREFIX = "lbl_"
        fun privateLabelId(urn: String) = "$PRIVATE_PREFIX$urn"
    }
}

/** The per-address display state the roster carries beside the derivation outputs. */
data class AddressFlags(val labelId: String?, val hidden: Boolean)

/** The real store: one wallet's sealed document, opened once and written back after every mutation. */
class DeviceAddressMetaStore(
    private val walletId: String,
    private val repository: AddressMetaRepository,
    private val coordinates: AddressCoordinates = NativeAddressCoordinates,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : AddressMetaStore {

    private val mutex = Mutex()
    private var book: NativeAddressBook? = null

    // Every call runs here: on [io], since a call loads, seals and syncs a file and its callers are on the main
    // thread, and one at a time.
    private suspend fun <T> serialized(block: suspend () -> T): T = withContext(io) { mutex.withLock { block() } }

    /** The open book, loading it on first use. A CORRUPT document is quarantined and replaced with an empty one —
     * the repository has already proved it unreadable, and the alternative is a wallet that can never record
     * another address. */
    private fun openBook(): NativeAddressBook {
        book?.let { return it }
        val loaded = try {
            repository.load(walletId)
        } catch (e: IllegalArgumentException) {
            quarantineAndStartEmpty(e)
        } catch (e: javax.crypto.AEADBadTagException) {
            quarantineAndStartEmpty(e)
        } catch (e: javax.crypto.BadPaddingException) {
            quarantineAndStartEmpty(e)
        }
        return (loaded ?: NativeAddressBook.open()).also { book = it }
    }

    private fun quarantineAndStartEmpty(cause: Exception): NativeAddressBook? {
        // Named, never silent: the user's own labels are in that file, and "it started empty" is something
        // they are owed an explanation for even when the explanation is only in a log.
        Log.w("AddressMetaStore", "address metadata for $walletId is unreadable (${cause.javaClass.simpleName}); quarantining")
        runCatching { repository.quarantineIfCorrupt(walletId) }
        return null
    }

    private fun persist(b: NativeAddressBook) {
        try {
            repository.save(walletId, b)
        } catch (e: Exception) {
            // A failed write leaves the in-memory book ahead of disk, which is the honest state: the edit the
            // user just made is on screen and will be written again by the next mutation. Never a crash, and
            // never a rollback that would take their edit off the screen with no explanation.
            Log.w("AddressMetaStore", "could not persist address metadata for $walletId: ${e.javaClass.simpleName}")
        }
    }

    override suspend fun recorded(chainKey: String, branch: AddressBranch): List<RecordedAddress> =
        serialized {
            val onChain = openBook().addressesForChain(chainKey)
            if (onChain.isEmpty()) return@serialized emptyList()
            val byUrn = onChain.associateBy { it.urn }
            // The bound is the chain's whole recorded count, which is an upper bound for either branch.
            recordedPrefix(
                coordinates, walletId, chainKey, ACCOUNT,
                change = branch == AddressBranch.CHANGE,
                bound = onChain.size,
            ) { byUrn.containsKey(it) }
                .map { RecordedAddress(it, byUrn.getValue(it).encoded) }
        }

    override suspend fun countFor(chainKey: String): Int = recorded(chainKey, AddressBranch.EXTERNAL).size

    override suspend fun seedIfEmpty(chainKey: String, receiving: Int, change: Int): Int {
        val existing = recorded(chainKey, AddressBranch.EXTERNAL)
        if (existing.isNotEmpty()) return existing.size
        val urns = coordinates.batchUrns(walletId, chainKey, ACCOUNT, change = false, start = 0, count = receiving)
            .orEmpty() +
            if (change <= 0) {
                emptyList()
            } else {
                coordinates.batchUrns(walletId, chainKey, ACCOUNT, change = true, start = 0, count = change)
                    .orEmpty()
            }
        if (urns.isEmpty()) return 0 // a family the core declines coordinates for has nothing to seed
        record(urns.map { RecordedAddress(it, "") })
        return recorded(chainKey, AddressBranch.EXTERNAL).size
    }

    override suspend fun record(entries: List<RecordedAddress>) {
        if (entries.isEmpty()) return
        serialized {
            val b = openBook()
            entries.forEach { b.record(it.urn, it.encoded) }
            persist(b)
        }
    }

    override suspend fun flagsFor(urns: List<String>): Map<String, AddressFlags> = serialized {
        val b = openBook()
        urns.mapNotNull { urn ->
            b.find(urn)?.let { urn to AddressFlags(it.labelId.ifEmpty { null }, it.hidden) }
        }.toMap()
    }

    override suspend fun labels(): List<Label> = serialized {
        openBook().labels().map { Label(it.id, it.name, it.color.ifEmpty { null }) }
    }

    override suspend fun setLabel(urn: String, name: String?, color: String?) = serialized {
        val b = openBook()
        val previous = b.find(urn)?.labelId?.ifEmpty { null }
        val next = if (name.isNullOrBlank()) {
            b.setLabelId(urn, "")
            null
        } else {
            // The id is derived from the URN, which is globally unique — the same encoded address on two
            // chains is two addresses. So a rename FORKS a private label for this address rather than
            // editing one that other addresses may be wearing.
            val id = AddressMetaStore.privateLabelId(urn)
            b.setLabel(id, name.trim(), color.orEmpty())
            b.setLabelId(urn, id)
            id
        }
        // Drop the now-unreferenced PRIVATE label. Only a private one: removing a shared label would
        // cascade it off every address that carries it, which is not what "clear this address's label" means.
        if (previous != null && previous != next && previous.startsWith(AddressMetaStore.PRIVATE_PREFIX)) {
            b.removeLabel(previous)
        }
        persist(b)
    }

    override suspend fun setHidden(urn: String, hidden: Boolean) = serialized {
        val b = openBook()
        b.setHidden(urn, hidden)
        persist(b)
    }

    private companion object {
        const val ACCOUNT = 0
    }
}

/** The recorded prefix of one branch, page by page. A refused first page means nothing is recorded; a refused
 * later page fails, because reading it as empty would give out an address twice. */
internal fun recordedPrefix(
    coordinates: AddressCoordinates,
    walletId: String,
    chainKey: String,
    account: Int,
    change: Boolean,
    bound: Int,
    isRecorded: (String) -> Boolean,
): List<String> {
    val prefix = ArrayList<String>()
    var start = 0
    while (start < bound) {
        val count = minOf(AddressService.MAX_DERIVE_BATCH_COUNT, bound - start)
        val page = coordinates.batchUrns(walletId, chainKey, account, change, start, count)
        if (page == null) {
            if (start == 0) return prefix
            error("the core refused recorded leaves $start..${start + count - 1} on $chainKey")
        }
        val recorded = page.takeWhile(isRecorded)
        prefix += recorded
        if (recorded.size < count) break
        start += count
    }
    return prefix
}

/** The store of a device with no address book attached, as in unit tests: nothing recorded, no labels, and writes
 * are dropped. */
object NoAddressMeta : AddressMetaStore {
    override suspend fun recorded(chainKey: String, branch: AddressBranch): List<RecordedAddress> = emptyList()
    override suspend fun countFor(chainKey: String): Int = 0
    override suspend fun seedIfEmpty(chainKey: String, receiving: Int, change: Int): Int = 0
    override suspend fun record(entries: List<RecordedAddress>) = Unit
    override suspend fun flagsFor(urns: List<String>): Map<String, AddressFlags> = emptyMap()
    override suspend fun labels(): List<Label> = emptyList()
    override suspend fun setLabel(urn: String, name: String?, color: String?) = Unit
    override suspend fun setHidden(urn: String, hidden: Boolean) = Unit
}

/** The process-scoped holder, attached at startup exactly as [app.airnox.vault.wallet.WalletStore] is: the
 * repository needs a filesDir, and the surfaces that want a store are constructed far from the Activity that has
 * one. */
object AddressMetaStores {

    private var repository: AddressMetaRepository? = null
    private val stores = mutableMapOf<String, AddressMetaStore>()

    /** Bind the durable repository. Call once at app startup. */
    fun attach(repository: AddressMetaRepository) {
        this.repository = repository
        stores.clear() // a re-attach is a different filesDir; a cached store would hold the old one
    }

    /** The store for [walletId] — [NoAddressMeta] when nothing is attached (tests, previews). */
    @Synchronized
    fun of(walletId: String): AddressMetaStore {
        val repo = repository ?: return NoAddressMeta
        return stores.getOrPut(walletId) { DeviceAddressMetaStore(walletId, repo) }
    }

    /** [walletId]'s address-book document for a session to serve over META_PULL ([SessionAddressBooks]). */
    @Synchronized
    fun sessionDocument(walletId: String): ByteArray? = SessionAddressBooks.documentFor(repository, walletId)

    /** Forget [walletId] and remove its document — the wallet-deletion path. */
    @Synchronized
    fun forget(walletId: String) {
        stores.remove(walletId)
        runCatching { repository?.wipe(walletId) }
            .onFailure { Log.w("AddressMetaStore", "could not remove metadata for $walletId: ${it.javaClass.simpleName}") }
    }
}
