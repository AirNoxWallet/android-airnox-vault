package app.airnox.vault.wallet

import androidx.compose.runtime.mutableStateListOf
import app.airnox.vault.crypto.HardwareEnvelopeLockedException
import app.airnox.vault.journal.ActionJournals
import app.airnox.vault.journal.ActionRecords
import app.airnox.vault.journal.JournalSink
import app.airnox.vault.journal.recordQuietly
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Canonical identity of a device wallet, shared by every surface that projects a per-surface view. A [cold]
 * wallet stays sealed at the app unlock and opens only by its own Unlock. */
data class DeviceWallet(val id: String, val name: String, val seedModeLabel: String, val cold: Boolean = false)

/** Single source of truth for "which wallets the device holds". Every surface projects its own view from this one
 * list - the address home (WalletCatalog), the pairing ACL (WalletRegistry), sync, and the Wallets manager - so
 * they can never disagree on a wallet's id/name. */
object WalletStore {
    private var vault: WalletVault? = null

    /** Where an added, renamed or deleted wallet is recorded; a test puts a recording sink here. */
    @Volatile
    internal var journal: () -> JournalSink? = { ActionJournals.journal }

    @Volatile
    internal var clock: () -> Long = System::currentTimeMillis
    private val backing = mutableStateListOf<DeviceWallet>()
    private val state = MutableStateFlow<List<DeviceWallet>>(emptyList())

    /** Observable, read-only view. Mutate only through [add]/[remove]. */
    val wallets: List<DeviceWallet> get() = backing

    /** The same list as [wallets], as a flow: a copy taken after each mutation. */
    val walletsState: StateFlow<List<DeviceWallet>> = state.asStateFlow()

    private val leaving = MutableStateFlow<Set<String>>(emptySet())

    /** The wallets whose delete has started and not yet ended ([beginLeaving], [endLeaving]); held by the process. */
    val leavingState: StateFlow<Set<String>> = leaving.asStateFlow()

    /** A delete of [id] starts: from here until [endLeaving] no grant may name it ([staying]). Called before its grants
     * are dropped. */
    fun beginLeaving(id: String) = leaving.update { it + id }

    /** The delete of [id] ended, whether the wallet went or stayed. */
    fun endLeaving(id: String) = leaving.update { it - id }

    /** The ids this device holds and is not deleting. */
    fun staying(): Set<String> {
        // The deletes FIRST: one that ends between the two reads is then still excluded, or its wallet already gone.
        val going = leaving.value
        return state.value.mapTo(mutableSetOf()) { it.id } - going
    }

    // Every mutation ends here, so the flow never lags the snapshot list.
    private fun published() {
        state.value = backing.toList()
    }

    /** Bind the durable store and load its registry into memory. Call once at app startup. */
    @Synchronized
    fun attach(vault: WalletVault) {
        this.vault = vault
        backing.clear()
        backing.addAll(vault.entries().map { it.device() })
        published()
    }

    /** TEST-ONLY: unbind the vault a test attached, so the store is the in-memory double the other tests expect. */
    @Synchronized
    internal fun detachForTest() {
        vault = null
    }

    /** Register a created/imported wallet under its derived wallet id [id] (the `wi:`) from its already-sealed
     * seed frame ([sealedSeed]). */
    @Synchronized
    fun add(
        id: String,
        name: String,
        seedModeLabel: String,
        sealedSeed: ByteArray,
        imported: Boolean,
        cold: Boolean = false,
    ): DeviceWallet {
        val v = vault
        val entry = v?.add(id, name, seedModeLabel, sealedSeed, cold) ?: VaultEntry(id, name, seedModeLabel, cold)
        val wallet = entry.device()
        val existing = backing.indexOfFirst { it.id == wallet.id }
        if (existing >= 0) backing[existing] = wallet else backing.add(wallet)
        published()
        recordQuietly(journal) {
            ActionRecords.walletAdded(clock(), imported, wallet.id, wallet.name, wallet.seedModeLabel)
        }
        return wallet
    }

    /** Rename a wallet, writing through to the vault. Returns whether it happened — false for an unknown id, or a
     * record key the keystore cannot give now ([refusedWhileLocked]). */
    @Synchronized
    fun rename(id: String, name: String): Boolean {
        val index = backing.indexOfFirst { it.id == id }
        if (index < 0) return false
        val v = vault
        // With a vault attached the durable record is the authority: if it refuses (an unknown or
        // malformed record), nothing on screen changes either. Without one — the unit tests — the
        // in-memory list is the whole store.
        val held = backing[index]
        val entry = if (v != null) refusedWhileLocked { v.rename(id, name) } ?: return false else VaultEntry(id, name, held.seedModeLabel, held.cold)
        val old = held.name
        backing[index] = entry.device()
        published()
        if (old != entry.name) recordQuietly(journal) { ActionRecords.walletRenamed(clock(), entry.id, old, entry.name) }
        return true
    }

    /** Marks a wallet cold or hot, writing through to the vault. It neither opens nor closes the wallet's seed. */
    @Synchronized
    fun setCold(id: String, cold: Boolean): Boolean {
        val index = backing.indexOfFirst { it.id == id }
        if (index < 0) return false
        val v = vault
        val held = backing[index]
        val entry = if (v != null) refusedWhileLocked { v.setCold(id, cold) } ?: return false else VaultEntry(id, held.name, held.seedModeLabel, cold)
        backing[index] = entry.device()
        published()
        if (held.cold != entry.cold) recordQuietly(journal) {
            ActionRecords.walletMarked(clock(), entry.id, entry.name, entry.cold)
        }
        return true
    }

    // A record the vault cannot open or seal now: the change is refused like an unknown record's, nothing is written.
    private fun refusedWhileLocked(change: () -> VaultEntry?): VaultEntry? = try {
        change()
    } catch (e: HardwareEnvelopeLockedException) {
        null
    }

    /** Device-originated 'wallet remove' (the real store writes a canon_lifecycle tombstone). A removal the vault
     * refused throws, and is not recorded. */
    @Synchronized
    fun remove(id: String) {
        vault?.remove(id)
        val index = backing.indexOfFirst { it.id == id }
        if (index < 0) {
            published()
            return
        }
        val gone = backing.removeAt(index)
        published()
        recordQuietly(journal) { ActionRecords.walletDeleted(clock(), gone.id, gone.name) }
    }

    /** The sealed SWKS frame for [id], or null. Used by the unlock gate to verify the app password. */
    fun sealedSeed(id: String): ByteArray? = vault?.sealedSeed(id)

    /** True when any wallet's sealed seed is the windowed key's envelope ([SwksHardwareEnvelope.isCurrent]), cold ones
     * included: that key must then never be replaced. Reads every wallet's file. */
    fun holdsWindowedSeal(): Boolean = wallets.any { w -> sealedSeed(w.id)?.let(SwksHardwareEnvelope::isCurrent) == true }

    private fun VaultEntry.device() = DeviceWallet(id, name, seedModeLabel, cold)
}
