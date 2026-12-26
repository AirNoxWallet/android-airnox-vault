package app.airnox.vault.device

import app.airnox.vault.crypto.SapFingerprint
import app.airnox.vault.diag.Log
import app.airnox.vault.journal.ActionJournals
import app.airnox.vault.journal.ActionRecords
import app.airnox.vault.journal.JournalSink
import app.airnox.vault.journal.recordQuietly
import app.airnox.vault.transport.HostCardUri
import app.airnox.vault.transport.NativePeerStore
import app.airnox.vault.transport.SapPairingSession
import app.airnox.vault.transport.SapSession
import app.airnox.vault.wallet.WalletStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong

/** The process-wide holder of the single [DeviceCoordinator]. No secret is kept here: the password is the caller's
 * and is never held after [bootstrap] returns. */
object DeviceCoordinatorHolder : DeviceGate, PeerDirectory {
    private const val TAG = "AirNoxDevice"
    private var coordinator: DeviceCoordinator? = null
    private var log: (String) -> Unit = {}
    private val mutex = Mutex()

    /** Where a landed write that changed who may ask this phone, or for which wallet, is recorded with who made
     * it: the person ([forgetPeer], [changeGrant]) or the desktop ([removePeer], [unbindWallet]). */
    @Volatile
    internal var journal: () -> JournalSink? = { ActionJournals.journal }

    /** A wallet's name now, for an entry that names it; a test puts its own here. */
    @Volatile
    internal var walletName: (String) -> String? = { id -> WalletStore.walletsState.value.find { it.id == id }?.name }

    /** The wallets a grant may name now; a test puts its own here. */
    @Volatile
    internal var heldWallets: () -> Set<String> = WalletStore::staying

    // The record holding [static] before a write changes it, or null when the roster cannot say.
    private fun peerBefore(c: DeviceCoordinator, static: ByteArray): NativePeerStore.Peer? =
        runCatching { c.pairedPeers().firstOrNull { it.staticPub.contentEquals(static) } }.getOrNull()

    private fun journalUnpaired(static: ByteArray, before: NativePeerStore.Peer?, byDesktop: Boolean) =
        recordQuietly(journal) {
            ActionRecords.unpaired(
                System.currentTimeMillis(), byDesktop, SapFingerprint.of(static), before?.name,
                before?.boundWallets.orEmpty(), walletName,
            )
        }

    private fun require(): DeviceCoordinator =
        coordinator ?: throw IllegalStateException("no DeviceCoordinator is attached")

    /** REVOCATIONS OWED: desktops that unpaired themselves ([removePeer]) while the roster could not be written. Until
     * its removal lands such a desktop is refused a session and is not listed as paired; the write is tried again at
     * every unlock, session open, roster read and recorded pairing. Touched under [mutex] alone. */
    private val revocationsOwed = LinkedHashMap<String, ByteArray>()

    private fun owes(static: ByteArray): Boolean = StaticHex.encode(static) in revocationsOwed

    // Tries each owed removal again; one that lands, or finds its record gone, is owed no more. Under [mutex], off the
    // main thread. A write that fails again stays owed and is not thrown: the caller has its own answer to give.
    private fun settleRevocations(c: DeviceCoordinator) {
        val owed = revocationsOwed.values.iterator()
        while (owed.hasNext()) {
            val static = owed.next()
            val before = peerBefore(c, static)
            val removed = try {
                c.removePeer(static)
            } catch (e: VirtualMachineError) {
                throw e
            } catch (_: Throwable) {
                continue
            }
            owed.remove()
            if (removed) {
                rosterMembershipChanged()
                journalUnpaired(static, before, byDesktop = true)
            }
        }
    }

    // [settleRevocations] when anything is owed, on the background context every roster write uses. Under [mutex].
    private suspend fun settleOwed(c: DeviceCoordinator) {
        if (revocationsOwed.isNotEmpty()) withContext(Dispatchers.Default) { settleRevocations(c) }
    }

    private val identity = MutableStateFlow<String?>(null)
    private val membership = MutableStateFlow(0)
    private val writes = MutableStateFlow(0)

    /** The device's own SAP identity fingerprint (peer_id) for this session, or null when un-activated (locked,
     *  unattached, or no secure hardware). [identityState] moves when the identity lands or drops. */
    val identityFingerprint: String? get() = identity.value
    val identityState: StateFlow<String?> = identity.asStateFlow()

    /** Moves whenever the set of paired desktops changes, so a responder resolves its desktop again. A grant, a
     * name or a replay floor does not move it. */
    val rosterVersion: Int get() = membership.value
    val rosterVersionState: StateFlow<Int> = membership.asStateFlow()

    /** Moves on EVERY roster write that landed, membership or not: a session's replay floor (which stamps the
     * record's last-seen time), a desktop's name, a grant, an unbind, a removal, a pairing. */
    val rosterWrites: Int get() = writes.value
    val rosterWritesState: StateFlow<Int> = writes.asStateFlow()

    // Called inside each write's own background context, under [mutex], so the bumps are serialized.
    private fun rosterMembershipChanged() {
        membership.update { it + 1 }
        rosterWritten()
    }

    private fun rosterWritten() {
        writes.update { it + 1 }
    }

    /** Install the single coordinator, FIRST-WINS: a process-scoped object built once, so it (and its bootstrapped
     *  identity) survives Activity recreation. A second attach is ignored. [log] takes the bootstrap's warnings
     *  (injected so a JVM test, where `android.util.Log` throws, can read them). */
    fun attach(c: DeviceCoordinator, log: (String) -> Unit = { Log.w(TAG, it) }) {
        if (coordinator != null) return
        coordinator = c
        this.log = log
    }

    /** Test only: drops the attached coordinator and the identity. Nothing in the app calls this. */
    internal fun detachForTest() {
        coordinator = null
        identity.value = null
        revocationsOwed.clear()
    }

    /** Whether the identity is bootstrapped for this session (used by the host to skip a redundant re-bootstrap on
     *  a recreation, while still re-bootstrapping on a genuine re-unlock). */
    fun isReady(): Boolean = identityFingerprint != null

    /** Opens the identity and the roster for this unlocked session under [password], off the main thread, then
     * refreshes the fingerprint. Logs a failure and a re-minted identity, never a secret. */
    suspend fun bootstrap(password: CharArray) = mutex.withLock {
        val c = coordinator ?: return@withLock
        withContext(Dispatchers.Default) {
            c.onUnlock(password)
            // Inside the block: a lock that cancels it lets onUnlock finish, then throws on the way out, before a log
            // placed after it could run.
            c.lastError().takeIf { it.isNotEmpty() }?.let { log("AirGap bootstrap did not activate: $it") }
            if (c.identityReminted()) log("AirGap identity re-minted over a corrupt one: every pairing was dropped")
            if (c.identityReady()) settleRevocations(c)
        }
        identity.value = c.identityPublic()?.let { SapFingerprint.of(it) }
    }

    /** This device's own static public key, as a copy. It is public: a paired desktop pins it. */
    suspend fun identityPublic(): ByteArray? = mutex.withLock { require().identityPublic() }

    /** Drop the session state (identity + roster), serialized against an in-flight [bootstrap] so a lock can never
     *  overtake a bootstrap's commit. No-op if unattached. */
    suspend fun lock() = mutex.withLock {
        relockEpoch.incrementAndGet() // an endpoint opened across this lock is stale — see [openOrClose]
        coordinator?.onLock()
        identity.value = null
    }

    /** Counts relocks, so an endpoint opened across one is recognised and closed. A check in the caller cannot
     * work, because the relock is what cancels the caller. */
    private val relockEpoch = AtomicLong(0)

    /** Run [open] and make sure whatever it produced is not left behind. */
    private suspend fun <T : AutoCloseable> openOrClose(open: (Long) -> T): T {
        val epoch = relockEpoch.get()
        var opened: T? = null
        try {
            return withContext(Dispatchers.Default) { open(epoch).also { opened = it } }
        } catch (e: Throwable) {
            opened?.close() // includes the cancellation case, where withContext discarded a live endpoint
            throw e
        }
    }

    /** Refuse an endpoint that a relock overtook: it was armed against an identity/roster now torn down. */
    private fun guardAgainstRelock(epoch: Long, endpoint: AutoCloseable) {
        if (relockEpoch.get() != epoch) {
            endpoint.close()
            throw IllegalStateException("the device was locked while this endpoint was opening")
        }
    }

    // ---- The serialized roster writes: a relock and a session's write exclude each other, and a write on a locked
    // roster throws ----

    override suspend fun persistPeerCounter(connectedStatic: ByteArray, counter: ULong): Boolean =
        mutex.withLock {
            // Off-main: the save re-seals the document under the hardware envelope and writes it.
            withContext(Dispatchers.Default) {
                require().persistPeerCounter(connectedStatic, counter).also { landed -> if (landed) rosterWritten() }
            }
        }

    override suspend fun removePeer(connectedStatic: ByteArray): Boolean = mutex.withLock {
        withContext(Dispatchers.Default) {
            // Owed BEFORE the write and struck off when it answers: a throw of any kind (a locked or detached
            // roster, a failed save, a cancellation that discards the answer) then leaves the revocation owed.
            val owed = StaticHex.encode(connectedStatic)
            revocationsOwed[owed] = connectedStatic.copyOf()
            val c = require()
            val before = peerBefore(c, connectedStatic)
            c.removePeer(connectedStatic).also { removed ->
                revocationsOwed.remove(owed)
                if (removed) {
                    rosterMembershipChanged()
                    journalUnpaired(connectedStatic, before, byDesktop = true)
                }
            }
        }
    }

    override suspend fun nameDesktop(connectedStatic: ByteArray, advertisedModel: String): Boolean =
        mutex.withLock {
            // Off-main like the other two session writes: a landed stamp re-seals + rewrites the document.
            withContext(Dispatchers.Default) {
                require().nameDesktop(connectedStatic, advertisedModel).also { landed -> if (landed) rosterWritten() }
            }
        }

    override suspend fun unbindWallet(connectedStatic: ByteArray, walletId: String): Boolean =
        withContext(NonCancellable) {
            // NON-CANCELLABLE, wait included, like a grant: the desktop has already been told the removal is
            // recorded, and a cancellation here would unwind silently with the grant still on disk.
            mutex.withLock {
                withContext(Dispatchers.Default) {
                    val c = require()
                    val before = peerBefore(c, connectedStatic)
                    c.unbindWallet(connectedStatic, walletId).also { landed ->
                        if (!landed) return@also
                        rosterWritten()
                        recordQuietly(journal) {
                            ActionRecords.withdrawnByDesktop(
                                System.currentTimeMillis(), walletId, walletName(walletId),
                                SapFingerprint.of(connectedStatic), before?.name,
                            )
                        }
                    }
                }
            }
        }

    /** Remove a wallet from every paired desktop's grant — see [DeviceCoordinator.dropWalletFromAllPeers]. Throws
     * when unattached or locked, like every roster write. */
    suspend fun dropWalletGrants(walletId: String): Int = withContext(NonCancellable) {
        // Non-cancellable, wait included: a wallet delete runs its forget only after this returns.
        mutex.withLock {
            withContext(Dispatchers.Default) {
                require().dropWalletFromAllPeers(walletId).also { changed -> if (changed > 0) rosterWritten() }
            }
        }
    }

    // ---- PeerDirectory: what a peers SCREEN may read and edit ------------------------------------------ The read
    // is cheap and native-only, but takes the lock too: a write REPLACES the held store, so a read racing one would
    // be reading a closed handle.

    override suspend fun pairedPeers(): List<NativePeerStore.Peer> = mutex.withLock {
        val c = require()
        settleOwed(c)
        // Throws when unattached or locked, never an empty stand-in. A desktop whose revocation is still owed is not
        // paired, whatever the disk says: no responder names it and no screen offers it.
        c.pairedPeers().filterNot { owes(it.staticPub) }
    }

    override suspend fun changeGrant(
        connectedStatic: ByteArray,
        change: GrantChange,
    ): Set<String>? = withContext(NonCancellable) {
        // NON-CANCELLABLE, wait included, for the reason [recordPairedPeer] states: a Compose scope cancelling here
        // would unwind as an ordinary CancellationException — no throw the caller reports, no log — and the user
        // would be left looking at a grant that never reached disk.
        mutex.withLock {
            withContext(Dispatchers.Default) {
                val c = require()
                val before = peerBefore(c, connectedStatic)
                // Read under [mutex], which a delete's grant drop takes too: a wallet on its way out is refused here or
                // dropped by that drop, so no order of the two leaves it shared.
                c.changeGrant(connectedStatic, change, heldWallets()).also { now ->
                    if (now == null) return@also
                    rosterWritten()
                    // The grant's diff, one entry per wallet; a grant that could not be read before records nothing.
                    val was = before ?: return@also
                    runCatching {
                        ActionRecords.bindingsChanged(
                            System.currentTimeMillis(), SapFingerprint.of(connectedStatic), was.name, was.boundWallets,
                            now, walletName,
                        )
                    }.getOrDefault(emptyList()).forEach { r -> recordQuietly(journal) { r } }
                }
            }
        }
    }

    override suspend fun setProAllowed(connectedStatic: ByteArray, allowed: Boolean): Boolean =
        withContext(NonCancellable) {
            // Non-cancellable, wait included, like a grant.
            mutex.withLock {
                withContext(Dispatchers.Default) {
                    require().setProAllowed(connectedStatic, allowed).also { landed -> if (landed) rosterWritten() }
                }
            }
        }

    override suspend fun forgetPeer(connectedStatic: ByteArray): Boolean = withContext(NonCancellable) {
        // Non-cancellable, wait included, for the same reason as a grant, and more so: a half-dropped revocation
        // would leave a desktop the user believes is forgotten still authorized on disk.
        mutex.withLock {
            withContext(Dispatchers.Default) {
                val c = require()
                val before = peerBefore(c, connectedStatic)
                c.removePeer(connectedStatic).also { removed ->
                    revocationsOwed.remove(StaticHex.encode(connectedStatic)) // the record is gone either way
                    if (removed) {
                        rosterMembershipChanged()
                        journalUnpaired(connectedStatic, before, byDesktop = false)
                    }
                }
            }
        }
    }

    /** A decoy session outside the slot ([DeviceCoordinator.openDecoySession]): it holds no identity and no
     * roster, so it needs no relock guard. Throws while locked, as a session's open does. */
    suspend fun openDecoySession(
        appPassword: CharArray,
        transport: SapSession.Transport,
        schemaMin: Int,
        schemaMax: Int,
        maxFramePayload: Int,
        maxMessageSize: Int,
    ): SapSession = mutex.withLock {
        require().openDecoySession(appPassword, transport, schemaMin, schemaMax, maxFramePayload, maxMessageSize)
    }

    // ---- SessionGate: opening a session, which only the slot owner is entitled to do -------------------

    override suspend fun openSession(
        appPassword: CharArray,
        connectedStatic: ByteArray,
        transport: SapSession.Transport,
        schemaMin: Int,
        schemaMax: Int,
        maxFramePayload: Int,
        maxMessageSize: Int,
    ): SapSession = mutex.withLock {
        // A desktop that unpaired itself is served nothing more, landed or not: the owed removal is tried first, and
        // one that still cannot land refuses the open as an unpaired static is refused.
        coordinator?.let { settleOwed(it) }
        check(!owes(connectedStatic)) { "openSession: this desktop unpaired itself; its removal is still owed" }
        // Off-main: opening unseals the device identity with Argon2id (~1s at production cost) — and that
        // second is exactly where a cancellation lands (a relock, a screen leaving, a link dropping).
        openOrClose { epoch ->
            require().openSession(
                appPassword, connectedStatic, transport, schemaMin, schemaMax, maxFramePayload, maxMessageSize,
            ).also { guardAgainstRelock(epoch, it) }
        }
    }

    // ---- PairingGate: the pairing flow's own, narrower entitlement ------------------------------------

    override suspend fun openPairingSession(
        appPassword: CharArray,
        transport: SapPairingSession.Transport,
        maxFramePayload: Int,
        maxMessageSize: Int,
        card: HostCardUri.HostCard?,
    ): SapPairingSession = mutex.withLock {
        openOrClose { epoch ->
            require().openPairingSession(appPassword, transport, maxFramePayload, maxMessageSize, card)
                .also { guardAgainstRelock(epoch, it) }
        }
    }

    override suspend fun recordPairedPeer(
        staticPub: ByteArray,
        name: String,
        transport: SapPairingSession.Transport,
    ) = withContext(NonCancellable) {
        // Not cancellable from the wait for [mutex] on: the pairing is already spent, and a cancelled write would
        // leave the desktop paired with a phone that does not know it.
        mutex.withLock {
            withContext(Dispatchers.Default) {
                require().recordPairedPeer(staticPub, name, transport)
                // A new pairing replaces the record whole, its grants emptied: nothing of the old one is owed.
                revocationsOwed.remove(StaticHex.encode(staticPub))
                rosterMembershipChanged()
            }
        }
    }
}
