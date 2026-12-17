package app.airnox.vault.wallet

import app.airnox.vault.diag.Log
import app.airnox.vault.wallet.NativeContactBook.Contact

/** What a contact write came to. */
sealed interface ContactWrite {
    /** The book changed and the change is on disk. */
    data object Saved : ContactWrite

    /** The book refused the write ([ContactRefusal], never [ContactRefusal.None]); nothing changed. */
    data class Refused(val refusal: ContactRefusal) : ContactWrite

    /** The change could not be written (a locked or failing store); the book reads as it was before it. */
    data object NotSaved : ContactWrite
}

/** One wallet's contact book as a screen uses it. Reads throw what the repository throws for a document it cannot
 * read now (a locked device: retry); a write answers a [ContactWrite] and never throws for a refusal or a failed
 * save. */
interface ContactStore {
    /** Every entry, in the book's order. */
    suspend fun contacts(): List<Contact>

    /** The entry for [address] (compared as the book compares addresses), or null. */
    suspend fun find(address: String): Contact?

    /** Adds [contact] to the book. */
    suspend fun add(contact: Contact): ContactWrite

    /** Replaces the entry for [address] with [contact], which may carry another address. */
    suspend fun update(address: String, contact: Contact): ContactWrite

    /** Removes the entry for [address]; [ContactRefusal.NotFound] when there is none. */
    suspend fun remove(address: String): ContactWrite
}

/** The real store: one wallet's sealed book, opened once and written back after every change. One monitor
 * serializes every call and [release]. */
class DeviceContactStore(
    private val walletId: String,
    private val repository: ContactBookRepository,
    private val log: (String) -> Unit = { Log.w(TAG, it) },
) : ContactStore {

    private val lock = Any()
    private var book: NativeContactBook? = null
    private var released = false

    private fun openBook(): NativeContactBook {
        book?.let { return it }
        val loaded = try {
            repository.load(walletId)
        } catch (e: IllegalArgumentException) {
            quarantine(e)
        } catch (e: javax.crypto.AEADBadTagException) {
            quarantine(e)
        } catch (e: javax.crypto.BadPaddingException) {
            quarantine(e)
        }
        return (loaded ?: NativeContactBook.open(walletId)).also { book = it }
    }

    private fun quarantine(cause: Exception): NativeContactBook? {
        log("contacts for $walletId are unreadable (${cause.javaClass.simpleName}); quarantining")
        runCatching { repository.quarantineIfCorrupt(walletId) }
        return null
    }

    // Applies [change] to the open book and saves it. A refusal changed nothing and is not saved; a failed open or
    // save answers NotSaved, and a failed save drops the book so the next call reads what the disk holds.
    private fun write(change: (NativeContactBook) -> ContactRefusal): ContactWrite = synchronized(lock) {
        if (released) return ContactWrite.NotSaved
        val b = try {
            openBook()
        } catch (e: Exception) {
            log("could not open contacts for $walletId: ${e.javaClass.simpleName}")
            return ContactWrite.NotSaved
        }
        val refusal = change(b)
        if (refusal != ContactRefusal.None) return ContactWrite.Refused(refusal)
        return try {
            repository.save(walletId, b)
            ContactWrite.Saved
        } catch (e: Exception) {
            log("could not save contacts for $walletId: ${e.javaClass.simpleName}")
            b.close()
            book = null
            ContactWrite.NotSaved
        }
    }

    override suspend fun contacts(): List<Contact> = synchronized(lock) {
        if (released) emptyList() else openBook().entries()
    }

    override suspend fun find(address: String): Contact? = synchronized(lock) {
        if (released) null else openBook().find(address)
    }

    override suspend fun add(contact: Contact): ContactWrite = write { it.add(contact) }

    override suspend fun update(address: String, contact: Contact): ContactWrite = write { it.update(address, contact) }

    override suspend fun remove(address: String): ContactWrite =
        write { if (it.remove(address)) ContactRefusal.None else ContactRefusal.NotFound }

    /** Drops the open book without saving, after any call in flight: the forget path. From here this store reads
     * empty and saves nothing, so a stale reference cannot write the forgotten wallet's book back. */
    internal fun release() = synchronized(lock) {
        released = true
        book?.close()
        book = null
    }

    private companion object {
        const val TAG = "ContactStore"
    }
}

/** The store with no repository attached: the JVM unit tests and the previews, which have neither a filesDir nor
 * the native library. */
object NoContacts : ContactStore {
    override suspend fun contacts(): List<Contact> = emptyList()
    override suspend fun find(address: String): Contact? = null
    override suspend fun add(contact: Contact): ContactWrite = ContactWrite.NotSaved
    override suspend fun update(address: String, contact: Contact): ContactWrite = ContactWrite.NotSaved
    override suspend fun remove(address: String): ContactWrite = ContactWrite.NotSaved
}

/** The process-scoped holder, attached at startup as [app.airnox.vault.ui.address.AddressMetaStores] is: one store
 * per wallet, kept for the process, because the open native book is the cache. */
object ContactStores {

    private var repository: ContactBookRepository? = null
    private var log: (String) -> Unit = {}
    private val stores = mutableMapOf<String, DeviceContactStore>()

    /** Bind the durable repository and where the stores' warnings go. Once at startup; a re-attach drops the cache. */
    @Synchronized
    fun attach(repository: ContactBookRepository, log: (String) -> Unit = { Log.w("ContactStore", it) }) {
        stores.values.forEach { it.release() }
        stores.clear()
        this.repository = repository
        this.log = log
    }

    /** Unbind the repository and drop every cached store, so [of] answers [NoContacts] again (the JVM tests). */
    @Synchronized
    internal fun detach() {
        stores.values.forEach { it.release() }
        stores.clear()
        repository = null
    }

    /** The store for [walletId]; [NoContacts] when nothing is attached. */
    @Synchronized
    fun of(walletId: String): ContactStore {
        val repo = repository ?: return NoContacts
        return stores.getOrPut(walletId) { DeviceContactStore(walletId, repo, log) }
    }

    /** Forget [walletId]'s book: the cached store and the document with its archives, the wallet-deletion path. A
     * wipe that leaves a file is logged, never thrown: the forget of the wallet itself must go on. */
    @Synchronized
    fun forget(walletId: String) {
        stores.remove(walletId)?.release()
        runCatching { repository?.wipe(walletId) }
            .onFailure { log("could not remove contacts for $walletId: ${it.javaClass.simpleName}") }
    }
}
