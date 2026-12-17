package app.airnox.vault.ui.wallets

import androidx.annotation.VisibleForTesting
import app.airnox.vault.R
import app.airnox.vault.text.UiMessage
import app.airnox.vault.ui.address.WalletUnlocker
import app.airnox.vault.wallet.WalletNameInput
import app.airnox.vault.wallet.WalletNames
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the Wallets screen shows: the step, the wallets as last read, the open question, the card being unlocked,
 * and the wallets whose delete is still running. */
data class WalletsState(
    val step: WalletsStep = WalletsStep.List,
    val wallets: List<ManagedWallet> = emptyList(),
    val dialog: WalletDialog? = null,
    val sharing: Sharing = Sharing.Loading,
    val unlockingId: String? = null,
    val askedWhileLocked: Set<String> = emptySet(),
    val deleteWaitedMs: Long = 0L,
    val deleteRefusal: UiMessage? = null,
    val deleting: Set<String> = emptySet(),
) {
    /** A device must always hold at least one wallet, so the last one not already being deleted cannot be deleted. */
    val canDelete: Boolean get() = wallets.count { it.id !in deleting } > 1

    fun walletById(id: String): ManagedWallet? = wallets.firstOrNull { it.id == id }
}

/** The Wallets screen's presenter: a list -> detail step machine with one question at a time over it. The ACL is
 * read once, behind a suspending seam that can refuse, and shown as a tri-state ([Sharing]). */
class WalletsController(
    private val directory: WalletDirectory,
    private val scope: CoroutineScope,
    // Opens a locked wallet's seed (behind its own device prompt). Null: nothing here can open one.
    private val unlocker: WalletUnlocker? = null,
    askedWhileLocked: Flow<Set<String>> = emptyFlow(),
    popToRootSignal: Flow<Int> = emptyFlow(),
    private val pause: suspend (Long) -> Unit = { delay(it) },
    restored: WalletDialog? = null,
    private val openQuestion: OpenWalletQuestion? = null,
) {
    private val mutable = MutableStateFlow(
        WalletsState(wallets = directory.wallets().toList(), deleting = directory.deleting.value),
    )
    private val backStack = ArrayList<WalletsStep>()
    private var countdown: Job? = null

    val state: StateFlow<WalletsState> = mutable.asStateFlow()

    val wallets: List<ManagedWallet> get() = directory.wallets()

    /** Whether a card's Unlock can open the seed here. */
    @VisibleForTesting
    val canUnlock: Boolean get() = unlocker != null

    val current: WalletsStep get() = state.value.step

    @VisibleForTesting
    val canGoBack: Boolean get() = backStack.isNotEmpty()

    /** A device must always hold at least one wallet, so the last one not already being deleted cannot be deleted. */
    val canDelete: Boolean get() = wallets.count { it.id !in directory.deleting.value } > 1

    init {
        scope.launch { loadSharing() }
        scope.launch { directory.changes.collect { refresh() } }
        scope.launch { directory.deleting.collect { ids -> mutable.update { it.copy(deleting = ids) } } }
        scope.launch { askedWhileLocked.collect { ids -> mutable.update { it.copy(askedWhileLocked = ids) } } }
        // The first value is whatever the counter had reached when the screen was built, not a tap.
        scope.launch { popToRootSignal.distinctUntilChanged().drop(1).collect { popToRoot() } }
        reopen(restored ?: openQuestion?.question)
    }

    /** Asks [question] again when its wallet is still listed and, for a delete, still deletable; else asks nothing. */
    private fun reopen(question: WalletDialog?) {
        val listed = question != null && directory.wallets().any { it.id == question.walletId }
        val allowed = question !is WalletDialog.Delete || (canDelete && question.walletId !in directory.deleting.value)
        ask(question.takeIf { listed && allowed })
    }

    /** Open [id]'s seed from its card. A cancel or a refusal leaves it locked and says nothing: the card still
     * offers Unlock. An open that lands is published by the directory's change signal. */
    fun unlock(id: String) {
        val open = unlocker ?: return
        if (state.value.unlockingId != null) return
        mutable.update { it.copy(unlockingId = id) }
        scope.launch {
            try {
                open.unlock(id)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // Stays locked; see above.
            } finally {
                mutable.update { it.copy(unlockingId = null) }
            }
        }
    }

    /** Reads the ACL; a refusal becomes the state that says so, and a cancellation (the screen leaving) nothing. */
    private suspend fun loadSharing() {
        val read = try {
            Sharing.Loaded(directory.sharing())
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Sharing.Unavailable(UiMessage.ofRefusal(t, R.string.wallets_sharing_unreadable))
        }
        mutable.update { it.copy(sharing = read) }
    }

    fun open(id: String) = goTo(WalletsStep.Detail(id))

    fun askRename(id: String) = ask(WalletDialog.Rename(id))

    /** Closes [id]'s seed now, from its card's menu. */
    fun lock(id: String) {
        directory.lock(id)
        refresh()
    }

    /** Marks [id] cold (its seed closes now) or hot (it opens at the next app unlock), from its card's menu.
     * Refused while [id]'s own Unlock runs: the open would land after the close and leave a cold wallet open. */
    fun markCold(id: String, cold: Boolean) {
        if (state.value.unlockingId == id) return
        if (directory.setCold(id, cold)) refresh()
    }

    /** A device must keep at least one wallet, so the last one's question never opens, nor one already being deleted. */
    fun askDelete(id: String) {
        if (canDelete && id !in directory.deleting.value) ask(WalletDialog.Delete(id))
    }

    fun dismissDialog() = ask(null)

    /** Whether [name] is a name a rename of wallet [id] would keep: not blank once cleaned, and not taken. */
    fun canRenameTo(id: String, name: String): Boolean =
        keptName(name).let { WalletNames.clean(it).isNotEmpty() && !nameTaken(id, it) }

    /** Whether a wallet other than [id] has [name] as it would be kept, compared as names are shown. */
    fun nameTaken(id: String, name: String): Boolean =
        WalletNames.isTaken(keptName(name), directory.wallets().filter { it.id != id }.map { it.name })

    /** Renames a wallet to [name], trimmed and cut to the typed-name limit; a blank name (one that shows nothing
     * once cleaned), or one another wallet has, is refused before it reaches the directory. */
    fun rename(id: String, name: String): Boolean {
        val kept = keptName(name)
        if (WalletNames.clean(kept).isEmpty() || nameTaken(id, kept)) return false
        val done = directory.rename(id, kept)
        if (done) {
            ask(null)
            refresh()
        }
        return done
    }

    /** The open delete question's answer: deletes its wallet once the wait is over, and nothing before. */
    fun deleteConfirmed() {
        val ask = state.value.dialog as? WalletDialog.Delete ?: return
        if (!DeleteCountdown.unlocked(state.value.deleteWaitedMs)) return
        confirmDelete(ask.walletId)
    }

    /** Removes the wallet and returns to the list, where a delete that did not happen says why. The last wallet is
     *  never removed: a wallet whose delete is running counts as gone until its answer. */
    fun confirmDelete(id: String) {
        if (!canDelete || id in directory.deleting.value) {
            // Its question closes rather than stay with a confirm that does nothing.
            if ((state.value.dialog as? WalletDialog.Delete)?.walletId == id) ask(null)
            return
        }
        val name = wallets.firstOrNull { it.id == id }?.name ?: id
        // Off the caller: a delete drops the wallet's grants first, which waits on the roster's lock. Started at once,
        // so the directory counts it before this returns. The directory's change signal publishes the list without
        // it; the answer (a refusal, or null for a wallet gone) is published here.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val refusal = directory.delete(id, name)
            mutable.update { it.copy(deleteRefusal = refusal) }
        }
        ask(null)
        backStack.clear()
        mutable.update { it.copy(step = WalletsStep.List) }
    }

    fun back() {
        if (backStack.isEmpty()) return
        val previous = backStack.removeAt(backStack.lastIndex)
        mutable.update { it.copy(step = previous) }
    }

    /** Back to the list, the question and the trail with it: what a tap on the lit tab means. */
    fun popToRoot() {
        ask(null)
        backStack.clear()
        mutable.update { it.copy(step = WalletsStep.List) }
    }

    private fun goTo(step: WalletsStep) {
        backStack.add(current)
        mutable.update { it.copy(step = step) }
    }

    /** Puts [question] over the step and in [openQuestion], restarting the delete wait for a delete question. */
    private fun ask(question: WalletDialog?) {
        countdown?.cancel()
        countdown = null
        openQuestion?.question = question
        mutable.update { it.copy(dialog = question, deleteWaitedMs = 0L) }
        if (question is WalletDialog.Delete) countdown = scope.launch { waitOutDelete() }
    }

    private suspend fun waitOutDelete() {
        var waited = 0L
        while (!DeleteCountdown.unlocked(waited)) {
            pause(DeleteCountdown.TICK_MS)
            waited += DeleteCountdown.TICK_MS
            mutable.update { it.copy(deleteWaitedMs = waited) }
        }
    }

    /** Publishes the wallets as the directory holds them now; a question or a detail about a gone one closes. */
    private fun refresh() {
        val held = directory.wallets().toList() // a copy: the state is what was read, not a view of the directory
        mutable.update { it.copy(wallets = held) }
        val asked = state.value.dialog
        if (asked != null && held.none { it.id == asked.walletId }) ask(null)
        val step = current
        if (step is WalletsStep.Detail && held.none { it.id == step.walletId }) back()
    }

    private fun keptName(name: String): String = WalletNameInput.cut(name.trim()).trim()
}
