package app.airnox.vault.device

import androidx.annotation.VisibleForTesting
import app.airnox.vault.crypto.HardwareEnvelopeLockedException
import app.airnox.vault.crypto.SapStaticRepository
import app.airnox.vault.transport.HostCardUri
import app.airnox.vault.transport.NativePeerStore
import app.airnox.vault.transport.SapPairingSession
import app.airnox.vault.transport.SapSession
import app.airnox.vault.transport.SapPeerStoreRepository
import app.airnox.vault.transport.ServedWallet
import app.airnox.vault.ui.address.AddressMetaStores
import app.airnox.vault.wallet.SeedModeTokens
import app.airnox.vault.wallet.WalletStore

/** The owner of the device's identity and of the paired-desktop roster. [onUnlock] opens the two documents sealed
 * under the app password. It owns every roster write and opens every session and pairing itself. */
class DeviceCoordinator(
    private val sapStaticRepo: SapStaticRepository,
    private val peerStoreRepo: SapPeerStoreRepository,
    // The wallet registry a session is opened with — every wallet this phone holds, open or not. Read at each open,
    // so a session serves the registry as it stood when the desktop connected.
    private val walletRegistry: () -> List<ServedWallet> = { SeedModeTokens.servedWallets(WalletStore.wallets) },
    // Each wallet's address-book document, read at each open beside the registry. Null for a book that could not be
    // read: that wallet is served no state.
    private val walletBook: (walletId: String) -> ByteArray? = { AddressMetaStores.sessionDocument(it) },
) {
    private var identityPublic: ByteArray? = null
    private var pairedStore: NativePeerStore? = null
    private var lastErrorMessage: String = ""

    /** Whether [bootstrapIdentity] had to MINT a fresh static this unlock (the corrupt-identity branch).
     *  It decides whether the roster is still meaningful — see [invalidatedRoster]. */
    private var identityWasReminted: Boolean = false

    /** Whether the last [onUnlock] minted a fresh identity over a corrupt one: every pairing it held was dropped. */
    fun identityReminted(): Boolean = identityWasReminted

    /** Whether the AirGap identity is bootstrapped AND the roster is loaded for this unlocked session (false in
     *  the locked state, before unlock, and after a non-activating unlock). */
    @VisibleForTesting
    fun identityReady(): Boolean = identityPublic != null

    /** The device's SAP static PUBLIC key (32-byte X25519) for this session, or null unless [identityReady]. A
     *  defensive copy — the caller cannot mutate the held identity. */
    fun identityPublic(): ByteArray? = identityPublic?.copyOf()

    /** Opens a pairing endpoint on this device's real, persisted identity, and never hands out the sealed frame. A
     * fresh identity would break every later session, so a missing one refuses. */
    fun openPairingSession(
        appPassword: CharArray,
        transport: SapPairingSession.Transport,
        maxFramePayload: Int,
        maxMessageSize: Int,
        card: HostCardUri.HostCard? = null,
    ): SapPairingSession {
        if (identityPublic == null) {
            throw IllegalStateException("openPairingSession: the AirGap identity is not bootstrapped (locked?)")
        }
        return sapStaticRepo.withSealedFrame { frame ->
            // RESPONDER, always: this device answers a desktop's pairing.
            SapPairingSession.open(
                SapPairingSession.Role.RESPONDER, appPassword, frame, transport, maxFramePayload,
                maxMessageSize, card,
            )
        }
    }

    /** Opens an operational session for the peer whose pinned static is [connectedStatic], on this device's
     * identity and the live roster, both read under one hold. An unpaired static throws rather than getting a
     * deny-all session. */
    fun openSession(
        appPassword: CharArray,
        connectedStatic: ByteArray,
        transport: SapSession.Transport,
        schemaMin: Int,
        schemaMax: Int,
        maxFramePayload: Int,
        maxMessageSize: Int,
    ): SapSession {
        if (identityPublic == null) {
            throw IllegalStateException("openSession: the AirGap identity is not bootstrapped (locked?)")
        }
        // Defence in depth: [onUnlock] commits the identity and the roster in one transaction, so a non-null identity
        // implies a non-null roster.
        val store = pairedStore
            ?: throw IllegalStateException("openSession: the roster is not bootstrapped (locked?)")
        val registry = walletRegistry()
        val books = registry.associate { it.wi to walletBook(it.wi) }
        return sapStaticRepo.withSealedFrame { frame ->
            SapSession.open(
                appPassword, frame, connectedStatic, store, transport, schemaMin, schemaMax,
                maxFramePayload, maxMessageSize, registry, books,
            )
        }
    }

    /** A responder that answers like a session and can serve nobody ([SapSession.openDecoy]): the identity is
     * unsealed and wiped as [openSession] unseals it, so both cost the same and leave the same cache. Throws while
     * locked. */
    fun openDecoySession(
        appPassword: CharArray,
        transport: SapSession.Transport,
        schemaMin: Int,
        schemaMax: Int,
        maxFramePayload: Int,
        maxMessageSize: Int,
    ): SapSession {
        if (identityPublic == null) {
            throw IllegalStateException("openDecoySession: the AirGap identity is not bootstrapped (locked?)")
        }
        return sapStaticRepo.withSealedFrame { frame ->
            SapSession.openDecoy(appPassword, frame, transport, schemaMin, schemaMax, maxFramePayload, maxMessageSize)
        }
    }

    /** Durably records a freshly paired desktop. This writes a whole record: a caller other than a pairing must
     * carry the peer's current counter forward, because null opens the replay window again. */
    @VisibleForTesting
    fun addPeer(peer: NativePeerStore.Peer) {
        val current = pairedStore
            ?: throw IllegalStateException("addPeer: the roster is not bootstrapped (locked?)")
        commitRoster(current, current.documentWithPeerUpserted(peer))
    }

    /** Durably records a verified peer with no rights: no wallet, no paid tier, no replay floor. The record is
     * built here and not by the caller, so "no rights by default" is structural. */
    fun recordPairedPeer(staticPub: ByteArray, name: String, transport: SapPairingSession.Transport) {
        addPeer(
            NativePeerStore.Peer(
                staticPub = staticPub,
                name = name,
                boundWallets = emptySet(),
                proAllowed = false,
                lastSeen = 0L,
                transport = transport,
                counter = null,
            ),
        )
    }

    /** Every paired desktop as a WHOLE record, ascending by peer_id — what a peers screen renders, and the only
     * way a revocation or an ACL edit obtains the STATIC it must key on. */
    fun pairedPeers(): List<NativePeerStore.Peer> =
        (pairedStore ?: throw IllegalStateException("pairedPeers: the roster is not bootstrapped (locked?)"))
            .peers()

    /** Applies [change] to the wallet grant of the peer pinned by [connectedStatic]; an id outside [held], the wallets
     * this device holds, is not added. Every other field is carried forward, replay floor included. Returns the grant
     * as written, or null when the peer is gone. Edit only with no session open: a session serves its own snapshot. */
    fun changeGrant(connectedStatic: ByteArray, change: GrantChange, held: Set<String>): Set<String>? {
        val current = pairedStore
            ?: throw IllegalStateException("changeGrant: the roster is not bootstrapped (locked?)")
        val existing = current.peers().firstOrNull { it.staticPub.contentEquals(connectedStatic) } ?: return null
        val next = change.appliedTo(existing.boundWallets, held)
        commitRoster(current, current.documentWithPeerUpserted(existing.withBindings(next)))
        return next
    }

    /** Sets the pro-tier consent of the peer pinned by [connectedStatic], its grant and replay floor carried forward.
     *  Returns false when no record holds the static; throws, and is ordered against a live session, as
     *  [changeGrant]. */
    fun setProAllowed(connectedStatic: ByteArray, allowed: Boolean): Boolean {
        val current = pairedStore
            ?: throw IllegalStateException("setProAllowed: the roster is not bootstrapped (locked?)")
        val existing = current.peers().firstOrNull { it.staticPub.contentEquals(connectedStatic) } ?: return false
        commitRoster(
            current,
            current.documentWithPeerUpserted(existing.withBindings(existing.boundWallets, proAllowed = allowed)),
        )
        return true
    }

    /** Runs [block] with the live roster. Throws [IllegalStateException] when the roster is not bootstrapped: an
     * empty stand-in would read as "no paired desktops". */
    @VisibleForTesting
    fun <T> withRoster(block: (NativePeerStore) -> T): T {
        val store = pairedStore
            ?: throw IllegalStateException("withRoster: the roster is not bootstrapped (locked?)")
        return block(store)
    }

    /** Why the last unlock did NOT activate the identity (empty when ready / idle): the reason, the document being
     *  opened and the cause's class name, never its message. Set on a locked or failed bootstrap;
     *  [DeviceCoordinatorHolder] logs it, since [onUnlock] never throws. */
    fun lastError(): String = lastErrorMessage

    /** Opens the identity and the roster under [password], which the unlock has already verified. It never throws:
     * a failure sets [lastError] and leaves [identityReady] false. */
    fun onUnlock(password: CharArray) {
        reset()
        var document = "identity" // which document a failure names: a constant, never input
        try {
            val public = bootstrapIdentity(password)
            document = "roster"
            val roster = if (identityWasReminted) invalidatedRoster() else bootstrapRoster()
            // Transactional commit — both bootstraps succeeded, so no half state can be observed.
            identityPublic = public
            pairedStore = roster
            lastErrorMessage = ""
        } catch (e: HardwareEnvelopeLockedException) {
            // The identity and the peer-store KEK share one locked signal; [abort] records which document was
            // being opened when it came.
            abort("AirGap bootstrap locked, retry after unlock", document, e)
        } catch (e: VirtualMachineError) {
            throw e // OOM / StackOverflow: the JVM is compromised — never swallow it, even for never-throw
        } catch (e: Throwable) {
            // Never throws on the unlock path, not even an Error. The inner catches stay Exception, so an Error is
            // never taken for corruption.
            abort("AirGap bootstrap failed", document, e)
        }
    }

    /** Drops the held state: the identity's public half and the roster. There is no secret in memory to wipe: the
     * private half stays sealed on disk. */
    fun onLock() = reset()

    /** Writes a finished session's replay floor to the peer's durable record. False only when the peer is gone or
     * the stored floor already covers [counter]; every other failure throws. The file is written before the held
     * roster changes. */
    fun persistPeerCounter(connectedStatic: ByteArray, counter: ULong): Boolean {
        // FAIL LOUD, never a silent no-op: without a roster there is nothing to advance, and returning
        // "nothing to persist" would let a caller drop an ACCEPTED counter on the floor — re-opening the
        // replay window this method exists to close, with no diagnostic. Mirrors the desktop's !booted_.
        val current = pairedStore
            ?: throw IllegalStateException("persistPeerCounter: the roster is not bootstrapped (locked?)")
        val advanced = current.documentWithAdvancedCounter(connectedStatic, counter) ?: return false
        commitRoster(current, advanced)
        return true
    }

    /** Stores the connected desktop's advertised name, durably. It only replaces a blank or a default name, never
     * one the user typed. */
    fun nameDesktop(connectedStatic: ByteArray, advertisedModel: String): Boolean {
        val current = pairedStore
            ?: throw IllegalStateException("nameDesktop: the roster is not bootstrapped (locked?)")
        if (advertisedModel.isBlank()) return false // never write a blank name
        val peer = current.peers().firstOrNull { it.staticPub.contentEquals(connectedStatic) }
            ?: return false // unknown peer — normal after an unpair raced the stamp
        if (peer.name == advertisedModel) return false
        //                                                the arm below also refuses every non-default value)
        if (peer.name.isNotBlank() && peer.name != SessionParams.DEFAULT_PEER_NAME) {
            return false // a name someone chose stands
        }
        val renamed = NativePeerStore.Peer(
            staticPub = peer.staticPub,
            name = advertisedModel,
            boundWallets = peer.boundWallets,
            proAllowed = peer.proAllowed,
            lastSeen = peer.lastSeen,
            transport = peer.transport,
            counter = peer.counter,
        )
        commitRoster(current, current.documentWithPeerUpserted(renamed))
        return true
    }

    /** Durably drops the peer pinned by [connectedStatic]; false when it was already gone. Any other non-removal
     * throws, so a revocation that did not happen never looks done. The caller must end a live session itself: it
     * serves from its own snapshot. */
    fun removePeer(connectedStatic: ByteArray): Boolean {
        val current = pairedStore
            ?: throw IllegalStateException("removePeer: the roster is not bootstrapped (locked?)")
        val reduced = current.documentWithPeerRemoved(connectedStatic) ?: return false
        commitRoster(current, reduced)
        return true
    }

    /** Durably removes [walletId] from the grant of the peer pinned by [connectedStatic]. False when there is
     * nothing to remove, so a retried unbind converges. A live session keeps serving its snapshot. */
    fun unbindWallet(connectedStatic: ByteArray, walletId: String): Boolean {
        val current = pairedStore
            ?: throw IllegalStateException("unbindWallet: the roster is not bootstrapped (locked?)")
        val existing = current.peers().firstOrNull { it.staticPub.contentEquals(connectedStatic) }
            ?: return false
        if (walletId !in existing.boundWallets) return false
        commitRoster(current, current.documentWithPeerUpserted(existing.withBindings(existing.boundWallets - walletId)))
        return true
    }

    /** DURABLY removes [walletId] from EVERY paired desktop's grant, which is what removing a wallet from this
     * phone does: a wallet added back must be ticked again, never shared back because a grant outlived it. */
    fun dropWalletFromAllPeers(walletId: String): Int {
        var changed = 0
        while (true) {
            val current = pairedStore
                ?: throw IllegalStateException("dropWalletFromAllPeers: the roster is not bootstrapped (locked?)")
            val holder = current.peers().firstOrNull { walletId in it.boundWallets } ?: return changed
            commitRoster(current, current.documentWithPeerUpserted(holder.withBindings(holder.boundWallets - walletId)))
            changed++
        }
    }

    /** The same record with [bound] as its grant and [proAllowed] as its pro consent — identity, clock, transport and
     *  the replay floor CARRIED FORWARD, which is the part a hand-assembled record forgets. */
    private fun NativePeerStore.Peer.withBindings(
        bound: Collection<String>,
        proAllowed: Boolean = this.proAllowed,
    ) = NativePeerStore.Peer(
        staticPub = staticPub,
        name = name,
        boundWallets = bound.toSet(),
        proAllowed = proAllowed,
        lastSeen = lastSeen,
        transport = transport,
        counter = counter,
    )

    /** Persist [document] and only THEN swap it in as the held roster, releasing the superseded handle. */
    private fun commitRoster(current: NativePeerStore, document: ByteArray) {
        val next = NativePeerStore.open(document)
        try {
            peerStoreRepo.save(next) // DURABLE FIRST
        } catch (e: Throwable) {
            // The write never happened; roster + disk stay as they were. A failure to release the
            // superseded copy must not REPLACE the save's exception — the caller needs the reason it could
            // not persist, not a secondary close fault.
            try {
                next.close()
            } catch (closeFailure: Throwable) {
                e.addSuppressed(closeFailure)
            }
            throw e
        }
        pairedStore = next
        current.close() // release the superseded native handle
    }

    /** Mint on first run, present-wins load thereafter, with corrupt-recovery. A LOCKED KEK propagates (abort), and
     *  so does a fault the quarantine finds no corruption behind; a CORRUPT identity is archived and re-minted ONCE
     *  (a lost identity is a re-pair). */
    private fun bootstrapIdentity(password: CharArray): ByteArray {
        identityWasReminted = false
        return try {
            sapStaticRepo.loadOrCreate(password)
        } catch (e: HardwareEnvelopeLockedException) {
            // ORDER-CRITICAL: this locked catch MUST stay ABOVE the generic catch(Exception) — both are Exception
            // subtypes, so reordering would silently route a merely-locked / transient KEK fault into the
            // quarantine+re-mint branch below, ROTATING the device identity (= invalidating every pairing).
            throw e
        } catch (e: Exception) {
            // Nothing archived: the document is healthy and the fault transient (memory, I/O). This unlock fails;
            // a retry would load the same identity and the re-mint below would then empty a healthy roster.
            if (!sapStaticRepo.quarantineIfCorrupt(password)) throw e
            val fresh = sapStaticRepo.loadOrCreate(password) // retry ONCE -> mints fresh; a second throw propagates
            identityWasReminted = true // every existing pairing was pinned to the static we just retired
            fresh
        }
    }

    /** The roster that survives an identity RE-MINT: an empty one, persisted over whatever was there. Every record
     * was pinned against the retired static, so those desktops can never complete a session again; keeping them
     * would list peers as paired, perhaps with wallet grants, though none can connect. */
    private fun invalidatedRoster(): NativePeerStore {
        val empty = NativePeerStore.open()
        try {
            peerStoreRepo.save(empty)
        } catch (e: Throwable) {
            try {
                empty.close()
            } catch (closeFailure: Throwable) {
                e.addSuppressed(closeFailure)
            }
            throw e
        }
        return empty
    }

    /** Load the roster (empty on first run), with corrupt-recovery. A LOCKED KEK propagates (abort); a CORRUPT
     *  roster is quarantined and reloaded empty (DEFAULT DENY). */
    private fun bootstrapRoster(): NativePeerStore {
        return try {
            peerStoreRepo.load() ?: NativePeerStore.open()
        } catch (e: HardwareEnvelopeLockedException) {
            // This catch must stay above catch(Exception): below it, a locked key would count as corruption and a
            // healthy roster would be archived, dropping every pairing and its replay floor.
            throw e
        } catch (e: Exception) {
            peerStoreRepo.quarantineIfCorrupt()          // archive the corrupt roster
            peerStoreRepo.load() ?: NativePeerStore.open() // retry ONCE -> empty after archive
        }
    }

    private fun abort(reason: String, document: String, cause: Throwable) {
        reset()
        lastErrorMessage = "$reason ($document): ${cause.javaClass.simpleName}"
    }

    private fun reset() {
        try {
            pairedStore?.close() // release the native roster handle
        } catch (e: Throwable) {
            // A native close() must NEVER abort teardown (or the unlock hot path): the handle is dropped below
            // regardless, and a leaked native map entry is far better than a throw escaping onUnlock / onLock.
        }
        pairedStore = null
        identityPublic = null
        lastErrorMessage = "" // idle == no error (matches the Desktop reset; onLock returns to a clean state)
    }
}
