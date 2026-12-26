package app.airnox.vault.ui.address

import app.airnox.vault.diag.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch

/** Lazy-unlock seam: open a wallet's native session on demand (its own device prompt and the held app password),
 * returning true if it opened. Keep-all: opening one wallet never closes another. */
fun interface WalletUnlocker {
    suspend fun unlock(walletId: String): Boolean
}

/** The address section's presenter, across every wallet the device holds: the steps, each wallet's derived pages
 * and counts, and the active wallet published as [state]. It reads no other wallet's store until asked to switch. */
class AddressController(
    private val catalog: WalletCatalog,
    private val scope: CoroutineScope,
    walletId: String? = null,
    changes: Flow<Unit> = emptyFlow(),
    private val log: (String) -> Unit = { Log.w("AddressController", it) }, // injected: the JVM test passes a no-op
    // Last, so a caller passes it as a trailing lambda.
    private val unlocker: WalletUnlocker,
) {
    /** The wallets this device holds, read through the catalog on every access: a wallet renamed on the Wallets
     * screen shows its new name here without a restart. */
    val wallets: List<WalletRef> get() = catalog.wallets()

    // Built on first visit and retained, so switching back to a wallet keeps what it derived.
    private val walletStates = mutableMapOf<String, WalletState>()

    var activeWalletId: String = walletId?.takeIf { id -> wallets.any { it.id == id } }
        ?: wallets.firstOrNull()?.id ?: error("the device must hold at least one wallet")
        private set

    private var step: AddressStep = AddressStep.Chains
    private val backStack = ArrayList<AddressStep>()

    // The wallet a lazy unlock is running for. One at a time: the system's biometric prompt is exclusive, so a
    // non-null value doubles as the in-flight guard, and only that wallet's Unlock says it is unlocking.
    private var unlockingWalletId: String? = null

    // One state for the detail's header control and the symbol it opens, so the two cannot disagree.
    private var qrShown = false

    private val mutable = MutableStateFlow(snapshotOf(materialize(activeWalletId)))

    /** The active wallet's projection; see [AddressState]. */
    val state: StateFlow<AddressState> = mutable.asStateFlow()

    init {
        loadOnce(active)
        scope.launch { changes.collect { publish() } }
    }

    private val active: WalletState get() = walletStates.getValue(activeWalletId)

    private fun materialize(id: String): WalletState =
        walletStates.getOrPut(id) { WalletState(catalog.service(id), catalog.meta(id)) }

    private fun loadOnce(state: WalletState) {
        loadLabelsOnce(state)
        loadCountsOnce(state)
    }

    private fun publish() {
        mutable.value = snapshotOf(active)
    }

    private fun snapshotOf(state: WalletState) = AddressState(
        step = step,
        tree = state.tree.copy(walletName = nameOf(state)),
        unlocked = state.service.isUnlocked(),
        unlocking = unlockingWalletId == activeWalletId,
        counts = state.counts.toMap(),
        uncounted = state.uncounted.toSet(),
        pages = state.pages.toMap(),
        declined = state.declined.toMap(),
        generating = state.inFlight.toSet(),
        labels = state.labels.toMap(),
        qrShown = qrShown,
    )

    private fun nameOf(state: WalletState): String =
        wallets.firstOrNull { it.id == activeWalletId }?.name ?: state.tree.walletName

    /** Lazy-unlock the active (locked) wallet: its own device prompt and its native session, keep-all. A cancelled
     * or failed unlock, or any fault, leaves it locked and Unlock offered. */
    fun requestUnlockActive() {
        if (active.service.isUnlocked() || unlockingWalletId != null) return
        val walletId = activeWalletId
        unlockingWalletId = walletId
        publish()
        scope.launch {
            try {
                unlocker.unlock(walletId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A JNI or I/O fault (a corrupt per-wallet frame) fails closed: the wallet stays locked.
                log("lazy unlock failed for $walletId: ${e.javaClass.simpleName}")
            } finally {
                unlockingWalletId = null
                publish()
            }
        }
    }

    val canGoBack: Boolean get() = backStack.isNotEmpty()

    /** Shows the detail's address as a QR symbol, or puts it away. */
    fun toggleQr() {
        qrShown = !qrShown
        publish()
    }

    fun hideQr() {
        if (!qrShown) return
        qrShown = false
        publish()
    }

    /** Open a chain's addresses, deriving its recorded set on the way in. */
    fun openChain(spec: ChainSpec) {
        deriveChain(spec)
        push(AddressStep.Addresses(spec))
    }

    /** Pull the wallet's label registry once per controller, off the caller: a row without its chip for a frame. */
    private fun loadLabelsOnce(state: WalletState) {
        if (state.labelsRequested) return
        state.labelsRequested = true
        scope.launch {
            try {
                state.meta.labels().forEach { state.labels[it.id] = it }
                publish()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A locked or unreadable document costs the chips, not the addresses.
                log("label load failed for ${state.tree.walletId}: ${e.javaClass.simpleName}")
            }
        }
    }

    /** Load every chain's recorded count once, one chain at a time: each is a native read of a sealed document,
     * and a row without its count reads as "still counting", which is what it is. */
    private fun loadCountsOnce(state: WalletState) {
        if (state.countsRequested) return
        state.countsRequested = true
        scope.launch {
            DeviceChains.ROSTER.forEach { spec ->
                try {
                    // Seeded on the READ: a chain nobody has opened would otherwise read `0 addresses`. A family
                    // the core declines coordinates for seeds nothing.
                    state.counts[spec.key] = if (spec.derivable) {
                        state.meta.seedIfEmpty(
                            spec.key,
                            receiving = RECEIVING_PAGE,
                            change = if (spec.hasChange) CHANGE_PAGE else 0,
                        )
                    } else {
                        state.meta.countFor(spec.key)
                    }
                    publish()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // A locked or unreadable document costs this row its count, not the screen; the row says so.
                    state.uncounted.add(spec.key)
                    publish()
                    log("count failed for ${spec.key}: ${e.javaClass.simpleName}")
                }
            }
        }
    }

    private fun deriveChain(spec: ChainSpec) {
        val state = active
        val extKey = pageKey(spec, AddressBranch.EXTERNAL)
        // Only an open session derives; a locked wallet opens the chain and derives nothing, and the chains offer
        // Unlock. So the native derive below runs only when it can succeed.
        if (!spec.derivable || !state.service.isUnlocked() || extKey in state.pages || extKey in state.inFlight) return
        state.inFlight.add(extKey)
        scope.launch {
            var answered = false
            try {
                // THE RECORDED SET, not a fixed page: a wallet whose owner generated three more receiving addresses
                // has eight, and showing five after a lock would look like a loss. Nothing recorded: the seed page.
                record(
                    state, spec, AddressBranch.EXTERNAL,
                    deriveFromZero(
                        state, spec, AddressBranch.EXTERNAL,
                        state.meta.countFor(spec.key).takeIf { it > 0 } ?: RECEIVING_PAGE,
                    ),
                )
                answered = true
                if (spec.hasChange) {
                    val changeCount = state.meta.recorded(spec.key, AddressBranch.CHANGE).size
                    record(
                        state, spec, AddressBranch.CHANGE,
                        deriveFromZero(state, spec, AddressBranch.CHANGE, changeCount.takeIf { it > 0 } ?: CHANGE_PAGE),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A native fault shows no addresses rather than crashing the coroutine. Never a fabricated one.
                log("derive failed for ${spec.chain.key()}: ${e.javaClass.simpleName}")
            } finally {
                state.inFlight.remove(extKey)
                // The count follows what was derived, so the chains row and the addresses cannot disagree. A read that
                // threw before the derive answered leaves the row as it was: "could not be counted" never becomes 0.
                if (answered) state.counts[spec.key] = state.pages[extKey]?.size ?: state.counts[spec.key] ?: 0
                publish()
            }
        }
    }

    /** Derives [count] leaves of [branch] from index 0, page by page. A refused first page is returned as it is; a
     * refused later one ends the list there. */
    private suspend fun deriveFromZero(state: WalletState, spec: ChainSpec, branch: AddressBranch, count: Int): DerivedPage {
        val entries = ArrayList<AddressEntry>(count)
        var start = 0
        while (start < count) {
            val size = minOf(AddressService.MAX_DERIVE_BATCH_COUNT, count - start)
            when (val page = state.service.derive(spec, branch, ACCOUNT, start, size)) {
                is DerivedPage.Addresses -> entries += page.entries
                is DerivedPage.Declined -> return if (entries.isEmpty()) page else DerivedPage.Addresses(entries)
            }
            start += size
        }
        return DerivedPage.Addresses(entries)
    }

    /** File one answer: a page replaces whatever was there, a refusal replaces it with its reason. */
    private fun record(state: WalletState, spec: ChainSpec, branch: AddressBranch, page: DerivedPage) {
        val key = pageKey(spec, branch)
        when (page) {
            is DerivedPage.Addresses -> {
                state.declined.remove(key)
                state.pages[key] = page.entries
            }
            is DerivedPage.Declined -> {
                // A page standing under an explanation of why there are none is the one state this pair must never
                // show. "+ Account" keeps its page and puts the reason beside it instead.
                state.pages.remove(key)
                state.declined[key] = page
            }
        }
        publish()
    }

    /** "+ Receiving address" / "+ Account": derive the next external coordinate and append it. The next free one
     * is what the device has RECORDED, the half that survives a lock; the page's size when nothing is. */
    fun generateNextReceiving(spec: ChainSpec) {
        if (!spec.derivable) return
        val state = active
        if (!state.service.isUnlocked()) return // locked: never derive
        val extKey = pageKey(spec, AddressBranch.EXTERNAL)
        if (extKey in state.inFlight) return // serialise: no lost update on rapid taps
        val page = state.pages[extKey] ?: return
        state.inFlight.add(extKey)
        publish()
        scope.launch {
            try {
                val next = state.meta.countFor(spec.key).takeIf { it > 0 } ?: page.size
                when (val more = state.service.derive(spec, AddressBranch.EXTERNAL, ACCOUNT, next, 1)) {
                    is DerivedPage.Addresses -> more.entries.firstOrNull()?.let { entry ->
                        // A page that grew clears the refusal beside it, or the reason would outlive its condition.
                        state.declined.remove(extKey)
                        state.pages[extKey] = (state.pages[extKey] ?: page) + entry
                    }
                    // The NEXT leaf declined: the family ran out of coordinates. The page stays, the reason beside it.
                    is DerivedPage.Declined -> state.declined[extKey] = more
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("generate-next failed for ${spec.chain.key()}: ${e.javaClass.simpleName}")
            } finally {
                state.inFlight.remove(extKey)
                publish()
            }
        }
    }

    /** VERIFY_ADDR: re-derive the cryptographic fields (urn, encoded, pubkey, path) independently for the
     * on-device comparison, keeping the roster [entry]'s device state (label, cold, hidden, ...), which no
     * derivation outputs. */
    fun verify(spec: ChainSpec, branch: AddressBranch, entry: AddressEntry) {
        val state = active
        if (!state.service.isUnlocked()) return // locked: never derive
        val originWalletId = activeWalletId
        val originStep = step
        scope.launch {
            try {
                val fresh = state.service.verify(spec, branch, ACCOUNT, entry.index)
                val merged = fresh.copy(
                    labelId = entry.labelId,
                    hidden = entry.hidden,
                    web3Used = entry.web3Used,
                    walletVersion = entry.walletVersion,
                    cold = entry.cold,
                )
                if (activeWalletId == originWalletId && step == originStep) push(AddressStep.Verify(spec, branch, merged))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A native fault stays on the detail rather than crashing.
                log("verify failed for ${spec.chain.key()}: ${e.javaClass.simpleName}")
            }
        }
    }

    fun openDetail(spec: ChainSpec, branch: AddressBranch, entry: AddressEntry) =
        push(AddressStep.Detail(spec, branch, entry))

    /** Open the master-key detail. There is nothing to look up: this device exports no account key. */
    fun openMasterKey() = push(AddressStep.MasterKey)

    /** Per-address label edit (last writer wins). SET upserts the label and repoints this address at it; CLEAR
     * empties only this address's reference, never removing a label others share. The store goes through the
     * core's cold-preserving setters, so a label edit can never clobber the cold tag outside the confirm gate. */
    fun setLabel(spec: ChainSpec, branch: AddressBranch, entry: AddressEntry, name: String) {
        val state = active
        val trimmed = name.trim()
        val previousId = entry.labelId
        val newLabelId = if (trimmed.isEmpty()) {
            null
        } else {
            val id = AddressMetaStore.privateLabelId(entry.urn) // the urn is globally unique: the same string differs across chains
            val color = previousId?.let { state.labels[it]?.color }
            state.labels[id] = Label(id, trimmed, color)
            id
        }
        updateEntry(state, spec, branch, entry.urn) { it.copy(labelId = newLabelId) }
        // Drop the now-unreferenced PRIVATE label; never a shared label id.
        if (previousId != null && previousId != newLabelId && previousId.startsWith(AddressMetaStore.PRIVATE_PREFIX)) {
            state.labels.remove(previousId)
        }
        publish()
        // ...and WRITE IT THROUGH: the lines above are this frame, this is after a lock. The store forks and drops
        // natively over the same cold-preserving upsert, so the durable copy and the shown one agree.
        writeThrough(state) { it.setLabel(entry.urn, trimmed.ifEmpty { null }, state.labels[newLabelId]?.color) }
    }

    /** Hide or unhide (a display flag on the roster record), written through to disk. */
    fun setHidden(spec: ChainSpec, branch: AddressBranch, entry: AddressEntry, hidden: Boolean) {
        val state = active
        updateEntry(state, spec, branch, entry.urn) { it.copy(hidden = hidden) }
        publish()
        writeThrough(state) { it.setHidden(entry.urn, hidden) }
    }

    /** Persist one metadata edit, off the caller. */
    private fun writeThrough(state: WalletState, edit: suspend (AddressMetaStore) -> Unit) {
        scope.launch {
            try {
                edit(state.meta)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("metadata write failed: ${e.javaClass.simpleName}")
            }
        }
    }

    private fun updateEntry(
        state: WalletState,
        spec: ChainSpec,
        branch: AddressBranch,
        urn: String,
        transform: (AddressEntry) -> AddressEntry,
    ) {
        val key = pageKey(spec, branch)
        val list = state.pages[key] ?: return
        var updated: AddressEntry? = null
        state.pages[key] = list.map { e -> if (e.urn == urn) transform(e).also { updated = it } else e }
        val u = updated
        val shown = step
        // The detail follows its entry in place: the same step, so the QR symbol stays as it was.
        if (u != null && shown is AddressStep.Detail && shown.entry.urn == urn) step = AddressStep.Detail(spec, branch, u)
    }

    fun back() {
        if (backStack.isNotEmpty()) show(backStack.removeAt(backStack.lastIndex))
    }

    private fun push(next: AddressStep) {
        backStack.add(step)
        show(next)
    }

    private fun show(next: AddressStep) {
        step = next
        qrShown = false
        publish()
    }

    private fun pageKey(spec: ChainSpec, branch: AddressBranch): String = AddressState.pageKey(spec, branch)

    /** One wallet's state; created lazily the first time that wallet is shown. Main thread. */
    private class WalletState(val service: AddressService, val meta: AddressMetaStore) {
        var labelsRequested = false
        var countsRequested = false
        val tree: WalletTree = service.tree()
        val labels = HashMap<String, Label>().apply { putAll(tree.labels.associateBy { it.id }) }

        /** How many addresses each chain holds, by chain key; absent = not read yet, never "none". */
        val counts = HashMap<String, Int>()

        /** The chains whose count could not be read: a row that says so rather than "counting" forever. */
        val uncounted = HashSet<String>()
        val pages = HashMap<String, List<AddressEntry>>()

        // What the DEVICE said when it declined a page: an answer, distinct from a page not asked for yet.
        val declined = HashMap<String, DerivedPage.Declined>()
        val inFlight = HashSet<String>() // external page keys deriving now
    }

    companion object {
        private const val ACCOUNT = 0
        private const val RECEIVING_PAGE = 5
        private const val CHANGE_PAGE = 2
    }
}
