package app.airnox.vault.ui.wallets

import androidx.compose.runtime.snapshotFlow
import app.airnox.vault.R
import app.airnox.vault.crypto.SapFingerprint
import app.airnox.vault.device.DeviceCoordinatorHolder
import app.airnox.vault.transport.NativePeerStore
import app.airnox.vault.wallet.ContactStores
import app.airnox.vault.wallet.WalletStore
import app.airnox.vault.ui.address.AddressMetaStores
import app.airnox.vault.text.UiMessage
import app.airnox.vault.wallet.WalletSession
import java.io.IOException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.withContext

/** The seam of the Wallets management view: the wallets this device holds and who may see each. The IDENTITIES
 * come from the shared [WalletStore] (durable once attached to the vault), so this view never disagrees with the
 * address home or the pairing ACL about an id or a name. */
interface WalletDirectory {
    fun wallets(): List<ManagedWallet>

    /** Emits each time [wallets] may answer differently: a wallet added, renamed or removed, a seed opened or
     * closed. The default never emits, for a directory that does not change by itself. */
    val changes: Flow<Unit> get() = emptyFlow()

    /** Rename a wallet. A rename touches the METADATA only: the sealed seed is not re-written, so no biometric
     * prompt fires and the creation order (recovered from the frame's mtime) does not move. */
    fun rename(id: String, name: String): Boolean

    /** Close [id]'s seed now; a hot wallet opens again at the next app unlock. */
    fun lock(id: String)

    /** Mark a wallet cold, which closes its seed now, or hot, which opens it at the next app unlock and not now. */
    fun setCold(id: String, cold: Boolean): Boolean

    /** Removes a wallet from this device. It is taken out of every paired desktop's grant first. Null once it is
     * gone, or why it was not deleted: a grant that cannot be dropped refuses the delete with nothing removed. */
    suspend fun delete(id: String, name: String): UiMessage?

    /** The wallets whose [delete] has started and not yet answered, held as long as the process, so a screen built
     * while a delete runs still counts it. */
    val deleting: StateFlow<Set<String>> get() = NOTHING_DELETING

    /** Which desktops hold each wallet in their grant, by wallet id. Throws when the roster cannot be read: an
     * empty map would claim that no desktop may see this wallet. */
    suspend fun sharing(): Map<String, List<SharedDesktop>>
}

/** The production [WalletDirectory]: the device's own wallet store and the durable grants. */
private val NOTHING_DELETING: StateFlow<Set<String>> = MutableStateFlow(emptySet())

/** The device half of forgetting a wallet: its seed, its registry entry, its address metadata and its contacts. */
private fun forgetWallet(id: String) {
    // Forget must zeroize the seed NOW: close the wallet's native session (a no-op if it isn't open) in
    // lockstep with removing it, so a forgotten wallet leaves no plaintext seed resident in memory until
    // the next relock's closeAll. close() is idempotent, so ordering vs the store write is immaterial.
    WalletSession.close(id)
    WalletStore.remove(id)
    // ...and the ADDRESS METADATA with it. A forgotten wallet whose sealed document stayed behind would leave the
    // complete list of its addresses, under the names its owner gave them, readable on the device — and it would come
    // back the moment a wallet with the same seed was re-added, since the wallet id is derived from the seed.
    AddressMetaStores.forget(id)
    // ...and its CONTACT BOOK: the people it pays, by name, would otherwise outlive it and return with the same seed.
    ContactStores.forget(id)
}

class DeviceWalletDirectory(
    private val peers: suspend () -> List<NativePeerStore.Peer> = { DeviceCoordinatorHolder.pairedPeers() },
    // Seams for the two halves of a delete, so a unit test can see their ORDER without the native session or disk.
    private val dropGrants: suspend (String) -> Unit = { DeviceCoordinatorHolder.dropWalletGrants(it) },
    private val forget: (String) -> Unit = ::forgetWallet,
    // Whether a wallet's seed is open now; isOpen asks native, which nothing can observe.
    private val seedOpen: (String) -> Boolean = { WalletSession.isOpen(it) },
    // Moves when the set of open seeds may have changed: the session's generation, which stays snapshot state while
    // composables read it too.
    private val opens: Flow<Int> = snapshotFlow { WalletSession.openGeneration },
    // Closes a wallet's seed; the session's own close.
    private val closeSeed: (String) -> Unit = { WalletSession.close(it) },
) : WalletDirectory {

    override val changes: Flow<Unit> get() = combine(WalletStore.walletsState, opens) { _, _ -> }

    override fun wallets(): List<ManagedWallet> = WalletStore.wallets.map { wallet ->
        ManagedWallet(
            id = wallet.id,
            name = wallet.name,
            fingerprint = wallet.id.take(8), // strict prefix = BIP-32 root fingerprint
            seedMode = wallet.seedModeLabel,
            // The phone keeps no version of its own for a wallet's metadata, so both read 0.
            canonEpoch = 0,
            bundleVersion = 0,
            seedOpen = seedOpen(wallet.id),
            cold = wallet.cold,
        )
    }

    override fun rename(id: String, name: String): Boolean = written { WalletStore.rename(id, name) }

    override fun lock(id: String) = closeSeed(id)

    override fun setCold(id: String, cold: Boolean): Boolean {
        // The seed closes before the mark is written, so a write that fails leaves the wallet locked, never open.
        if (cold) closeSeed(id)
        return written { WalletStore.setCold(id, cold) }
    }

    // A write the disk refused reads as a refused change, as a locked device's does: the caller is a tap on the
    // main thread, and the store's own throw would end the process there.
    private fun written(change: () -> Boolean): Boolean = try {
        change()
    } catch (e: IOException) {
        false
    }

    override val deleting: StateFlow<Set<String>> get() = WalletStore.leavingState

    override suspend fun delete(id: String, name: String): UiMessage? {
        WalletStore.beginLeaving(id)
        try {
            return forgetAfterGrants(id, name)
        } finally {
            WalletStore.endLeaving(id)
        }
    }

    private suspend fun forgetAfterGrants(id: String, name: String): UiMessage? = withContext(NonCancellable) {
        // Not cancellable as a whole: the grant and the wallet go together. The wallet id is derived from the seed,
        // so a grant left behind would share a re-imported copy with that desktop.
        try {
            dropGrants(id)
        } catch (_: Throwable) {
            return@withContext UiMessage.of(R.string.wallets_delete_refused_grants, name)
        }
        // A file that stays keeps the wallet listed; its address metadata and contacts go only after its files. Any
        // exception is said here (an IOException from the files, a SecurityException from the sweep, an exception from
        // the native close of its session), since a throw would reach the screen's scope, which has no handler.
        try {
            forget(id)
        } catch (_: Exception) {
            return@withContext UiMessage.of(R.string.wallets_delete_failed_files, name)
        }
        null
    }

    /** The ACL, inverted: the roster is peer -> wallets, and this screen asks wallet -> peers. */
    override suspend fun sharing(): Map<String, List<SharedDesktop>> {
        val roster = peers()
        val byWallet = LinkedHashMap<String, MutableList<SharedDesktop>>()
        roster.forEach { peer ->
            val desktop = SharedDesktop(name = peer.name, peerId = SapFingerprint.of(peer.staticPub))
            peer.boundWallets.forEach { walletId ->
                byWallet.getOrPut(walletId) { mutableListOf() }.add(desktop)
            }
        }
        return byWallet
    }
}
