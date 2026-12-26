package app.airnox.vault

import androidx.annotation.StringRes
import app.airnox.vault.data.AutoLockPolicy
import app.airnox.vault.device.StallPhase
import app.airnox.vault.transport.HostCardUri
import app.airnox.vault.transport.NfcApduGate
import app.airnox.vault.ui.address.HomeDestination
import app.airnox.vault.ui.pairing.PairingTransport
import app.airnox.vault.ui.contacts.ScannedContactHold
import app.airnox.vault.ui.scan.ScanAnswerHold
import app.airnox.vault.ui.session.ResponderArming
import app.airnox.vault.ui.shell.WorkspaceTab
import app.airnox.vault.ui.wallets.OpenWalletQuestion
import app.airnox.vault.wallet.ScannedContact
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What covers the app, in the order the host asks: no screen lock to seal under, no wallet, a closed vault. */
internal enum class HostGate { DEVICE_LOCK_REQUIRED, ONBOARDING, LOCKED, WORKSPACE }

/** What the host remembers across a recreation and a process death. */
internal data class HostRoute(
    val root: RootScreen = RootScreen.Wallets,
    val lastTab: WorkspaceTab = WorkspaceTab.WALLETS,
    val returnTo: RootScreen? = null,
    val popToRootSignal: Int = 0,
    val addressWalletId: String? = null,
    val pairingLinkOpen: Boolean = false,
    val scanLinkOpen: Boolean = false,
    val qrSessionLive: Boolean = false,
    /** The QR session screen signed a transaction whose receipt never came: the bare fact, nothing of the transaction. */
    val qrSignatureUnconfirmed: Boolean = false,
    val pairingNfcWaits: Boolean = false,
    val pairingWalletChoice: Boolean = false,
    val syncTarget: String? = null,
    val sessionAfterPairing: Boolean = false,
    val pairingAutoQr: Boolean = false,
    val pairingAutoBle: Boolean = false,
    val pairingAutoNfc: Boolean = false,
    val blePairUuid: String? = null,
    val bleSessionUuid: String? = null,
    val bleSessionPairUuid: String? = null,
    val pairingCard: String? = null,
    val backgroundedAt: Long = 0L,
    val stallNotice: StallNotice? = null,
    val syncAfterGrant: Boolean = false,
    /** The last BLE session's ending, kept above the card-free screen's wait until a session there opens or the
     * person leaves the responder's screens; a lock and a trip to the background keep it ([settled]). */
    val keptEnding: KeptEnding? = null,
)

/** What the workspace says after a device operation ended: the desktop stopped driving it, or a lock ended it. */
internal enum class StallNotice(@StringRes val message: Int) {
    SESSION_ENDED(R.string.session_stall_ended),
    SYNC_NOT_STARTED(R.string.session_stall_sync_not_started),
    CARD_UNANSWERED(R.string.session_stall_card_unanswered),
    IDLE_ENDED(R.string.session_stall_idle_ended),
    DESKTOP_UNREACHABLE(R.string.session_end_desktop_unreachable),
    SIGNED_THEN_LOST(R.string.session_end_signed_then_lost),
    LOCK_ENDED_QR_SESSION(R.string.session_lock_ended_qr_session),
    LOCK_ENDED_PAIRING(R.string.pairing_lock_ended);

    companion object {
        /** A BLE session's stall: no desktop came for the card, the one that came asked for nothing on a live
         * link, or its link went silent or dropped, which after [releasedSignature] sends the person to the
         * desktop first. */
        fun overBluetooth(phase: StallPhase, releasedSignature: Boolean = false): StallNotice = when (phase) {
            StallPhase.BLE_CARD_UNANSWERED -> CARD_UNANSWERED
            StallPhase.BLE_SESSION_IDLE -> IDLE_ENDED
            else -> if (releasedSignature) SIGNED_THEN_LOST else DESKTOP_UNREACHABLE
        }

        /** A QR session's stall: the desktop stayed silent, which after [releasedSignature] sends the person to it. */
        fun overQr(releasedSignature: Boolean): StallNotice = if (releasedSignature) SIGNED_THEN_LOST else SESSION_ENDED
    }
}

/** The words of a BLE session's ending ([app.airnox.vault.ui.session.SessionEnd.overBluetooth]) by name, so the
 * host can keep the last one in instance state ([HostRoute.keptEnding]). */
internal enum class KeptEnding(@StringRes val message: Int) {
    CLOSED(R.string.session_end_closed),
    SYNC_FINISHED(R.string.session_end_sync_finished),
    UNPAIRED(R.string.session_end_unpaired),
    IDLE_ENDED(R.string.session_stall_idle_ended),
    SIGNED_THEN_LOST(R.string.session_end_signed_then_lost),
    BLUETOOTH_OFF_HERE(R.string.session_end_bluetooth_off_here),
    DESKTOP_UNREACHABLE(R.string.session_end_desktop_unreachable);

    companion object {
        /** The ending worded [message]; null for words no BLE ending uses. */
        fun of(@StringRes message: Int): KeptEnding? = entries.firstOrNull { it.message == message }
    }
}

/** The facts the host reads and does not decide. */
internal data class HostInputs(
    val provisioned: Boolean = false,
    val firstWalletReady: Boolean = false,
    val vaultOpen: Boolean = false,
    val deviceSecure: Boolean = false,
    val foreground: Boolean = true,
    val autoLock: AutoLockPolicy? = null,
    val bluetoothPermissionHeld: Boolean = false,
)

/** One frame of the host: its [route], its [inputs], and what they decide. Pure. */
internal data class HostState(val route: HostRoute = HostRoute(), val inputs: HostInputs = HostInputs()) {
    /** A provisioned device is locked exactly when the vault session is closed; an unprovisioned one never is. */
    val locked: Boolean get() = inputs.provisioned && !inputs.vaultOpen

    val gate: HostGate
        get() = when {
            // No wallet can be sealed without the hardware key, which needs a secure screen lock first.
            !inputs.provisioned && !inputs.deviceSecure -> HostGate.DEVICE_LOCK_REQUIRED
            !inputs.provisioned || inputs.firstWalletReady -> HostGate.ONBOARDING
            locked -> HostGate.LOCKED
            else -> HostGate.WORKSPACE
        }

    // The phone serves desktops: not before the first run's onboarding is left.
    private val serves: Boolean get() = inputs.provisioned && !inputs.firstWalletReady

    /** The lit tab ([litTabFor]): the root's own, the last one on adding a wallet, none on a screen about the whole app. */
    val selectedTab: WorkspaceTab? get() = litTabFor(route.root, route.lastTab)

    /** The drawer's destination whose screen is shown, marked there; null on a screen no destination opens. */
    val currentDestination: HomeDestination? get() = HomeDestination.entries.firstOrNull { rootFor(it) == route.root }

    /** The card-free responder is the screen ([ResponderArming.shown]). */
    val shown: Boolean
        get() = ResponderArming.shown(
            responderIsTheScreen = route.root == RootScreen.BleScheduled,
            unlocked = !locked,
            foreground = inputs.foreground,
        )

    /** The card-free responder advertises ([ResponderArming.armed]); the NFC tap step stands it down too. */
    val armed: Boolean
        get() = ResponderArming.armed(
            provisioned = serves,
            unlocked = !locked,
            foreground = inputs.foreground,
            bluetoothPermissionHeld = inputs.bluetoothPermissionHeld,
            anotherLinkIsOpen = anotherLinkIsOpen(
                root = route.root,
                pairingLinkOpen = route.pairingLinkOpen,
                scanLinkOpen = route.scanLinkOpen,
                nfcPairingWaits = route.pairingNfcWaits,
            ),
        )

    /** Whether the responder runs at all: armed, or asked for by name (where its permission is granted). */
    val responderRuns: Boolean get() = shown || armed

    /** What the NFC card answers a reader; the tap step does not stand it down, as its link IS the card. */
    val nfcReadiness: NfcApduGate.Readiness
        get() = ResponderArming.nfcReadiness(
            provisioned = serves,
            unlocked = !locked,
            foreground = inputs.foreground,
            anotherLinkIsOpen = anotherLinkIsOpen(
                root = route.root,
                pairingLinkOpen = route.pairingLinkOpen,
                scanLinkOpen = route.scanLinkOpen,
            ),
            walletChoiceOpen = route.root == RootScreen.Pairing && route.pairingWalletChoice,
        )
}

/** What the host does to the rest of the app. */
internal interface HostEffects {
    fun appPassword(): CharArray?
    fun coordinatorReady(): Boolean
    suspend fun bootstrapCoordinator(password: CharArray)
    fun journalReady(): Boolean
    suspend fun openJournal(password: CharArray)
    suspend fun closeForLock()
    fun lockVault()
    fun presenceStarted()
    fun presenceStopped(nowMs: Long, vaultOpen: Boolean)
    fun presenceAutoLock(policy: AutoLockPolicy)
    suspend fun armNfc()
    fun disarmNfc(readiness: NfcApduGate.Readiness)
}

/** The host's decisions, without a toolkit: the gates, the root screen, the card routes, the auto-lock, and when
 * the responder and the NFC card run. The activity renders [state] and forwards every event here. Main thread. */
internal class HostController(
    private val scope: CoroutineScope,
    private val effects: HostEffects,
    route: HostRoute,
    deviceSecure: Boolean,
    private val vaultOpen: StateFlow<Boolean>,
    private val wallets: StateFlow<List<Any>>,
    private val autoLock: Flow<AutoLockPolicy>,
    private val rosterVersion: StateFlow<Int>,
    private val identity: StateFlow<String?>,
    private val now: () -> Long,
) {
    // The wallet list is not empty.
    private var stored = wallets.value.isNotEmpty()

    // The first run's onboarding holds the gate: from its commit's start on an empty store
    // ([onboardingCommitStarted]) across the store that commit makes, until the flow says how the commit ended
    // ([onboardingStored], else [onboardingEnded]), so that store neither locks nor ends the flow.
    private val firstRunHeld = MutableStateFlow(false)

    private val mutable = MutableStateFlow(
        HostState(
            route,
            HostInputs(
                provisioned = stored,
                vaultOpen = vaultOpen.value,
                deviceSecure = deviceSecure,
            ),
        ).settled(),
    )

    val state: StateFlow<HostState> = mutable.asStateFlow()

    /** What [MainActivity] saves in its instance state. */
    val route: HostRoute get() = mutable.value.route

    /** The Wallets question left open under another screen; a lock clears it with the screen. */
    val walletQuestion = OpenWalletQuestion()

    /** The Scan tab's shown answer, kept across a tab switch. Dropped on either edge of the vault (a latch that
     * lands while the lock's close runs goes before the workspace shows again) and when a desktop is paired or
     * removed (its known-desktop read would be stale). */
    val scanAnswer = ScanAnswerHold()

    /** The contact the Scan tab read for the address book, until its screen takes it; a lock drops it. */
    val scannedContact = ScannedContactHold()

    /** Start following the vault, the wallet list, the auto-lock policy and the NFC card's keys. Call once. */
    fun start() {
        scope.launch {
            wallets.collect { list ->
                stored = list.isNotEmpty()
                val provisioned = provisioned()
                changeInputs { copy(provisioned = provisioned) }
            }
        }
        // Off the vault-open STATE, not an unlock ACTION: every unlock path flips it, and a recreation finds the
        // coordinator ready and skips a second bootstrap. A newer edge cancels the older block and joins it: the
        // blocking native calls inside run to their end, so they read a copy a lock's zero-fill cannot reach.
        scope.launch {
            vaultOpen
                .onEach { open -> if (!open) closedEdge() }
                .collectLatest { open ->
                    scanAnswer.answer = null
                    scannedContact.take()
                    changeInputs { copy(vaultOpen = open) }
                    if (open) {
                        openedAway()
                        firstRunHeld.first { !it }
                        effects.appPassword()?.copyOf()?.let { password ->
                            try {
                                if (!effects.coordinatorReady()) effects.bootstrapCoordinator(password)
                                if (!effects.journalReady()) effects.openJournal(password)
                            } finally {
                                password.fill('\u0000')
                            }
                        }
                    } else {
                        effects.closeForLock()
                    }
                }
        }
        scope.launch { rosterVersion.drop(1).collect { scanAnswer.answer = null } }
        scope.launch {
            autoLock.collect { policy ->
                changeInputs { copy(autoLock = policy) }
                effects.presenceAutoLock(policy)
                evaluateAutoLock()
            }
        }
        // Re-read on a roster change and when the identity lands, so the card names this phone to the desktops
        // paired now.
        scope.launch {
            combine(mutable.map { it.nfcReadiness }, rosterVersion, identity) { readiness, version, id ->
                Triple(readiness, version, id)
            }.distinctUntilChanged().collectLatest { (readiness, _, _) ->
                if (readiness == NfcApduGate.Readiness.ARMED) effects.armNfc() else effects.disarmNfc(readiness)
            }
        }
    }

    /** The activity came to the front; [deviceSecure] is read again (a lock may have been set in Settings). */
    fun started(deviceSecure: Boolean) {
        changeInputs { copy(foreground = true, deviceSecure = deviceSecure) }
        effects.presenceStarted()
        evaluateAutoLock()
    }

    /** The activity left the front. */
    fun stopped() {
        val at = now()
        val open = mutable.value.inputs.let { it.provisioned && it.vaultOpen }
        changeInputs { copy(foreground = false) }
        if (open) changeRoute { copy(backgroundedAt = at) }
        effects.presenceStopped(at, vaultOpen = open)
    }

    // The vault closed: the gate locks and the route settles at once; the effects' teardown follows in the collector.
    private fun closedEdge() {
        scanAnswer.answer = null
        scannedContact.take()
        walletQuestion.question = null
        changeInputs { copy(vaultOpen = false, firstWalletReady = false) }
    }

    // A vault that opens while the activity is away (an unlock that finished after the stop) starts the auto-lock's
    // clock as a stop with it open would.
    private fun openedAway() {
        val inputs = mutable.value.inputs
        if (inputs.foreground || !inputs.provisioned) return
        val at = now()
        changeRoute { copy(backgroundedAt = at) }
        effects.presenceStopped(at, vaultOpen = true)
    }

    fun bluetoothPermission(held: Boolean) = changeInputs { copy(bluetoothPermissionHeld = held) }

    /** Lock (the navigation drawer): the gate follows the vault session. */
    fun lockNow() = effects.lockVault()

    /** A bottom-bar tap: another section navigates and clears the card routes; the lit one pops to its top. */
    fun selectTab(tab: WorkspaceTab) = changeRoute {
        when (val meaning = tabTapFor(tab, root)) {
            // Cleared only on a navigation: a tap on the lit Devices tab during a card arrival must not clear the
            // route under a pairing that is opening, or the responder re-arms into the race this prevents.
            is TabTap.Navigate -> leftRoute().copy(returnTo = null, root = meaning.to)
            // Nothing cleared, nothing navigated: each flow decides, which is how a pairing that owns the link refuses.
            TabTap.PopToRoot -> copy(popToRootSignal = popToRootSignal + 1)
        }
    }

    /** A drawer destination, opened from here: its Done returns to where it was opened. The screen already shown
     * changes nothing, so a screen never returns to itself. */
    fun openMenu(destination: HomeDestination) = open(rootFor(destination))

    /** The Scan tab read a contact's code: the address book opens on it, and its back returns to the Scan tab. Held in
     * memory only, for the address book's next view to take. */
    fun openScannedContact(contact: ScannedContact) {
        scannedContact.put(contact)
        open(RootScreen.Contacts)
    }

    /** About, from the drawer, as a destination is opened. */
    fun openAbout() = open(RootScreen.About)

    private fun open(to: RootScreen) = changeRoute {
        if (root == to) this else leftRoute().copy(returnTo = root, root = to)
    }

    /** Back from a screen not chosen from the bar: where it was opened from, else the last tab. */
    fun backToWorkspace() = changeRoute { backed() }

    /** The first run's onboarding starts its commit: the store it makes is held until that commit's end is said. */
    fun onboardingCommitStarted() {
        if (!stored) firstRunHeld.value = true
    }

    /** The first run's commit stored its wallet, and its onboarding shows the last step. The device is provisioned
     * from here on: the auto-lock runs, and a vault that closes takes the onboarding away for the lock. */
    fun onboardingStored() {
        if (!firstRunHeld.value) return
        firstRunHeld.value = false
        val provisioned = provisioned()
        val open = vaultOpen.value
        changeInputs { copy(provisioned = provisioned, firstWalletReady = open) }
        if (mutable.value.inputs.vaultOpen) openedAway()
    }

    /** The first run's onboarding is left for [landing], or, with null, its commit ended without one. An end
     * without a landing after the store locks the vault first, so it never shows the workspace. */
    fun onboardingEnded(landing: WorkspaceTab?) {
        if (!firstRunHeld.value && !mutable.value.inputs.firstWalletReady) return
        // Locked before the hold goes, so the coordinator setup waiting on it is cancelled, never started.
        if (landing == null && stored && vaultOpen.value) {
            effects.lockVault()
            closedEdge()
        }
        firstRunHeld.value = false
        val provisioned = provisioned()
        mutable.update { host ->
            val route = landing?.let { host.route.leftRoute().copy(returnTo = null, root = rootFor(it)) } ?: host.route
            val inputs = host.inputs.copy(provisioned = provisioned, firstWalletReady = false)
            host.copy(route = route, inputs = inputs).settled()
        }
        if (mutable.value.inputs.vaultOpen) openedAway()
    }

    /** An added wallet finished, or adding one was cancelled. */
    fun showWallets() = changeRoute { copy(root = RootScreen.Wallets) }

    fun addWallet() = changeRoute { copy(root = RootScreen.AddWallet) }

    /** A tap on a wallet card opens ITS chains. */
    fun openWallet(walletId: String) = changeRoute { copy(addressWalletId = walletId, root = RootScreen.Addresses) }

    fun scanLinkOpen(open: Boolean) = changeRoute { copy(scanLinkOpen = open) }

    fun pairingLinkOpen(open: Boolean) = changeRoute { copy(pairingLinkOpen = open) }

    /** What a lock must know of the QR session screen: [HostRoute.qrSessionLive], [HostRoute.qrSignatureUnconfirmed]. */
    fun qrSessionLive(live: Boolean, signatureUnconfirmed: Boolean = false) =
        changeRoute { copy(qrSessionLive = live, qrSignatureUnconfirmed = signatureUnconfirmed) }

    fun nfcCardWaits(waits: Boolean) = changeRoute { copy(pairingNfcWaits = waits) }

    fun walletChoice(open: Boolean) = changeRoute { copy(pairingWalletChoice = open) }

    /** A known desktop's card: the QR session, pinned to the static the card carried. */
    fun syncWith(staticHex: String, card: HostCardUri.HostCard?) = changeRoute {
        copy(
            pairingCard = savedCard(card),
            syncTarget = staticHex,
            sessionAfterPairing = false,
            root = RootScreen.Session,
        )
    }

    /** An unknown desktop's card: its page waits for PAIR_INIT scans, so the QR pairing opens at once. */
    fun pairNew(card: HostCardUri.HostCard?) = changeRoute {
        copy(pairingCard = savedCard(card), pairingAutoQr = true, root = RootScreen.Pairing)
    }

    /** A known desktop's Bluetooth-only card: the BLE session under the derived window and its pair-me shape. */
    fun syncWithBle(
        staticHex: String,
        sessionUuid: String,
        pairUuid: String,
        card: HostCardUri.HostCard?,
    ) = changeRoute {
        copy(
            pairingCard = savedCard(card),
            syncTarget = staticHex,
            bleSessionUuid = sessionUuid,
            bleSessionPairUuid = pairUuid,
            root = RootScreen.BleSession,
        )
    }

    /** An unknown desktop's Bluetooth-only card: the advertise step under the derived pair-me shape. */
    fun pairNewBle(pairUuid: String, card: HostCardUri.HostCard?) = changeRoute {
        copy(pairingCard = savedCard(card), pairingAutoBle = true, blePairUuid = pairUuid, root = RootScreen.Pairing)
    }

    /** An NFC card: the tap step, armed for that desktop. */
    fun pairNewNfc(card: HostCardUri.HostCard) = changeRoute {
        copy(pairingCard = savedCard(card), pairingAutoNfc = true, root = RootScreen.Pairing)
    }

    fun autoStartConsumed() = changeRoute {
        copy(pairingAutoQr = false, pairingAutoBle = false, pairingAutoNfc = false)
    }

    /** After a grant, where the bootstrap sync lands ([rootAfterGrant]). Only the QR session is pinned to the
     * desktop just paired; the card-free responder serves every paired desktop and carries no card. */
    fun syncNow(transport: PairingTransport, staticHex: String) = changeRoute {
        val next = rootAfterGrant(transport)
        copy(
            syncTarget = staticHex.takeIf { next == RootScreen.Session },
            sessionAfterPairing = next == RootScreen.Session,
            bleSessionUuid = null,
            bleSessionPairUuid = null,
            root = next,
            syncAfterGrant = next == RootScreen.BleScheduled,
        )
    }

    /** A desktop came to the card-free responder after "Share and sync": the sync started. */
    fun syncStarted() = changeRoute { copy(syncAfterGrant = false) }

    /** No desktop came within the wait after "Share and sync": back, with the notice; the responder stays armed. */
    fun syncNotStarted() = changeRoute {
        if (!syncAfterGrant) this else copy(syncAfterGrant = false, stallNotice = StallNotice.SYNC_NOT_STARTED).backed()
    }

    fun sessionExit() = changeRoute { copy(syncTarget = null, sessionAfterPairing = false).backed() }

    /** The forgotten desktop, over QR: the QR pairing opens at once. */
    fun sessionPairAgain() = changeRoute {
        copy(syncTarget = null, sessionAfterPairing = false, pairingAutoQr = true, root = RootScreen.Pairing)
    }

    fun bleSessionExit() = changeRoute { withoutBleSession().backed() }

    /** A device operation the desktop stopped driving: back where its screen came from, with [notice] shown there. */
    fun operationStalled(notice: StallNotice) = changeRoute {
        copy(sessionAfterPairing = false, stallNotice = notice).withoutBleSession().backed()
    }

    /** An ended BLE session waits again as the card-free responder, shown. */
    fun findableAgain() = changeRoute { withoutBleSession().copy(root = RootScreen.BleScheduled) }

    /** A BLE responder's session ended in the words [message]: kept above the card-free wait that follows. */
    fun responderEnded(@StringRes message: Int) = changeRoute { copy(keptEnding = KeptEnding.of(message)) }

    /** A BLE responder's session got past its handshake: the kept ending has done its work. */
    fun responderOpened() = changeRoute { copy(keptEnding = null) }

    /** The forgotten desktop, over Bluetooth: the advertise step under the same card's [pairUuid]. */
    fun bleSessionPairAgain(pairUuid: String) = changeRoute {
        withoutBleSession().copy(pairingAutoBle = true, blePairUuid = pairUuid, root = RootScreen.Pairing)
    }

    /** The responder holds a question: it takes the screen from wherever the user is, and where they WERE is kept,
     * so answering it puts them back. */
    fun deviceIsAsking(asking: Boolean) = mutable.update { host ->
        if (!ResponderArming.comesForward(asking, host.shown)) return@update host
        host.copy(route = host.route.copy(returnTo = host.route.root, root = RootScreen.BleScheduled)).settled()
    }

    // Relock on return, once the stored policy has loaded: before that, backgroundedAt is kept, so a stricter
    // stored policy is still applied when it arrives.
    private fun evaluateAutoLock() {
        val current = mutable.value
        val since = current.route.backgroundedAt
        val policy = current.inputs.autoLock
        if (!current.inputs.foreground || since == 0L || policy == null) return
        if (current.inputs.provisioned && policy.shouldLock(now() - since)) effects.lockVault()
        changeRoute { copy(backgroundedAt = 0L) }
    }

    // Whether the host treats the device as provisioned: the store holds a wallet and no first run holds the gate.
    private fun provisioned(): Boolean = stored && !firstRunHeld.value

    private fun changeRoute(change: HostRoute.() -> HostRoute) =
        mutable.update { it.copy(route = it.route.change().withoutStaleNotice(it.route)).settled() }

    private fun changeInputs(change: HostInputs.() -> HostInputs) =
        mutable.update { it.copy(inputs = it.inputs.change()).settled() }
}

/** What every state of the host settles to. The kept ending lives on the responder's screens only: the card-free
 * one, and the card-routed one that hands over. */
internal fun HostState.settled(): HostState {
    var next = route
    tabFor(next.root)?.let { if (it != next.lastTab) next = next.copy(lastTab = it) }
    if (gate == HostGate.LOCKED) {
        val ended = next.endedByLock() ?: next.stallNotice
        next = next.leftRoute().copy(
            root = rootAfterUnlock(next.root, next.lastTab),
            returnTo = null,
            qrSessionLive = false,
            qrSignatureUnconfirmed = false,
            stallNotice = ended,
        )
    }
    if (next.keptEnding != null && next.root != RootScreen.BleScheduled && next.root != RootScreen.BleSession) {
        next = next.copy(keptEnding = null)
    }
    return if (next == route) this else copy(route = next)
}

/** The card routes' state cleared: no tab or menu destination is a session, so a route left never hands the next
 * card route a stale desktop ([HostRoute.syncTarget]) or window. */
internal fun HostRoute.leftRoute(): HostRoute = copy(
    syncTarget = null,
    sessionAfterPairing = false,
    pairingAutoQr = false,
    pairingAutoBle = false,
    blePairUuid = null,
    bleSessionUuid = null,
)

// What a lock ends on the screen it lands on: a QR session still opening or serving, or a pairing that holds the link
// before its wallet choice (that step comes after the pairing is recorded, so nothing is left to start again).
private fun HostRoute.endedByLock(): StallNotice? = when {
    // First: "start it again from the desktop" would invite signing the same transfer twice.
    root == RootScreen.Session && qrSignatureUnconfirmed -> StallNotice.SIGNED_THEN_LOST
    root == RootScreen.Session && qrSessionLive -> StallNotice.LOCK_ENDED_QR_SESSION
    root == RootScreen.Pairing && pairingLinkOpen && !pairingWalletChoice -> StallNotice.LOCK_ENDED_PAIRING
    else -> null
}

private fun HostRoute.backed(): HostRoute = copy(root = returnTo ?: rootFor(lastTab), returnTo = null)

// A stall notice belongs to the screen the stall returned to: leaving that screen drops it. So does the wait for the
// sync a grant asked for, which only the card-free responder's own screen keeps.
private fun HostRoute.withoutStaleNotice(before: HostRoute): HostRoute {
    val notice = if (before.stallNotice != null && root != before.root) null else stallNotice
    return copy(stallNotice = notice, syncAfterGrant = syncAfterGrant && root == RootScreen.BleScheduled)
}

private fun HostRoute.withoutBleSession(): HostRoute =
    copy(syncTarget = null, bleSessionUuid = null, bleSessionPairUuid = null)

/** [HostRoute] as instance state: strings, booleans, an int and a long, enums by name. */
internal fun HostRoute.saved(): Map<String, Any?> = mapOf(
    "root" to root.name,
    "lastTab" to lastTab.name,
    "returnTo" to returnTo?.name,
    "popToRootSignal" to popToRootSignal,
    "addressWalletId" to addressWalletId,
    "pairingLinkOpen" to pairingLinkOpen,
    "scanLinkOpen" to scanLinkOpen,
    "qrSessionLive" to qrSessionLive,
    "qrSignatureUnconfirmed" to qrSignatureUnconfirmed,
    "pairingNfcWaits" to pairingNfcWaits,
    "pairingWalletChoice" to pairingWalletChoice,
    "syncTarget" to syncTarget,
    "sessionAfterPairing" to sessionAfterPairing,
    "pairingAutoQr" to pairingAutoQr,
    "pairingAutoBle" to pairingAutoBle,
    "pairingAutoNfc" to pairingAutoNfc,
    "blePairUuid" to blePairUuid,
    "bleSessionUuid" to bleSessionUuid,
    "bleSessionPairUuid" to bleSessionPairUuid,
    "pairingCard" to pairingCard,
    "backgroundedAt" to backgroundedAt,
    "stallNotice" to stallNotice?.name,
    "syncAfterGrant" to syncAfterGrant,
    "keptEnding" to keptEnding?.name,
)

/** The route [saved] wrote; a missing or mistyped field reads as its default. */
internal fun hostRouteOf(saved: Map<String, Any?>): HostRoute {
    val blank = HostRoute()
    fun text(key: String): String? = saved[key] as? String
    fun flag(key: String, default: Boolean): Boolean = saved[key] as? Boolean ?: default
    fun screen(key: String): RootScreen? = RootScreen.entries.firstOrNull { it.name == text(key) }
    fun tab(key: String): WorkspaceTab? = WorkspaceTab.entries.firstOrNull { it.name == text(key) }
    return HostRoute(
        root = screen("root") ?: blank.root,
        lastTab = tab("lastTab") ?: blank.lastTab,
        returnTo = screen("returnTo"),
        popToRootSignal = saved["popToRootSignal"] as? Int ?: blank.popToRootSignal,
        addressWalletId = text("addressWalletId"),
        pairingLinkOpen = flag("pairingLinkOpen", blank.pairingLinkOpen),
        scanLinkOpen = flag("scanLinkOpen", blank.scanLinkOpen),
        qrSessionLive = flag("qrSessionLive", blank.qrSessionLive),
        qrSignatureUnconfirmed = flag("qrSignatureUnconfirmed", blank.qrSignatureUnconfirmed),
        pairingNfcWaits = flag("pairingNfcWaits", blank.pairingNfcWaits),
        pairingWalletChoice = flag("pairingWalletChoice", blank.pairingWalletChoice),
        syncTarget = text("syncTarget"),
        sessionAfterPairing = flag("sessionAfterPairing", blank.sessionAfterPairing),
        pairingAutoQr = flag("pairingAutoQr", blank.pairingAutoQr),
        pairingAutoBle = flag("pairingAutoBle", blank.pairingAutoBle),
        pairingAutoNfc = flag("pairingAutoNfc", blank.pairingAutoNfc),
        blePairUuid = text("blePairUuid"),
        bleSessionUuid = text("bleSessionUuid"),
        bleSessionPairUuid = text("bleSessionPairUuid"),
        pairingCard = text("pairingCard"),
        backgroundedAt = saved["backgroundedAt"] as? Long ?: blank.backgroundedAt,
        stallNotice = StallNotice.entries.firstOrNull { it.name == text("stallNotice") },
        syncAfterGrant = flag("syncAfterGrant", blank.syncAfterGrant),
        keptEnding = KeptEnding.entries.firstOrNull { it.name == text("keptEnding") },
    )
}
