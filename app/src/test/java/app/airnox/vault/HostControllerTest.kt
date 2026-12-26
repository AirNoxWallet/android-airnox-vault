package app.airnox.vault

import app.airnox.vault.data.AutoLockPolicy
import app.airnox.vault.device.StallPhase
import app.airnox.vault.transport.HostCardUri
import app.airnox.vault.transport.NfcApduGate
import app.airnox.vault.transport.SapSession
import app.airnox.vault.ui.address.HomeDestination
import app.airnox.vault.ui.pairing.PairingTransport
import app.airnox.vault.ui.session.SessionEnd
import app.airnox.vault.ui.shell.WorkspaceTab
import app.airnox.vault.ui.wallets.WalletDialog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import app.airnox.vault.ui.scan.ScanDesktopController
import app.airnox.vault.wallet.ScannedContact
import org.junit.Test

/** The host's decisions, lifted out of the activity's composition: the gates, the route each control leaves, the
 * card routes' state, the arming, the auto-lock, the coordinator's drive off the vault and the NFC card's. */
class HostControllerTest {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After
    fun stop() = scope.cancel()

    private inner class Rig(
        route: HostRoute = HostRoute(),
        wallets: Int = 1,
        open: Boolean = true,
        secure: Boolean = true,
        permission: Boolean = true,
        policy: AutoLockPolicy? = AutoLockPolicy.AFTER_1_MIN,
        password: String? = "pw",
        ready: Boolean = false,
    ) {
        val vault = MutableStateFlow(open)
        val wallets = MutableStateFlow<List<Any>>(List(wallets) { "w$it" })
        val autoLock = MutableStateFlow(policy)
        val roster = MutableStateFlow(0)
        val identity = MutableStateFlow<String?>(null)
        var clock = 100_000L
        val calls = mutableListOf<String>()
        var password: CharArray? = password?.toCharArray()
        var ready = ready
        var journalHeld = false
        // The arrays the unlock effects were handed, in call order.
        val received = mutableListOf<CharArray>()
        // A lock lands inside the bootstrap: the session's array is zero-filled, as VaultSession.close() does.
        var lockMidBootstrap = false
        // When set, the bootstrap waits on it, so a lock can cancel the effect in flight.
        var held: CompletableDeferred<Unit>? = null
        // When set, the held bootstrap does not see a cancellation, as a blocking native call does not.
        var nonCancellable = false
        // When set, the lock's teardown waits on it, past a cancellation, as AppPresence.closeForLock runs.
        var closeHeld: CompletableDeferred<Unit>? = null
        val effects = object : HostEffects {
            override fun appPassword(): CharArray? = this@Rig.password
            override fun coordinatorReady(): Boolean = this@Rig.ready
            override suspend fun bootstrapCoordinator(password: CharArray) {
                received += password
                if (lockMidBootstrap) this@Rig.password?.fill('\u0000')
                val run: suspend () -> Unit = {
                    held?.await()
                    calls += "bootstrap:${String(password)}"
                }
                if (nonCancellable) withContext(NonCancellable) { run() } else run()
            }
            override fun journalReady(): Boolean = journalHeld
            override suspend fun openJournal(password: CharArray) {
                received += password
                calls += "journal:${String(password)}"
            }
            override suspend fun closeForLock() {
                calls += "closeForLock"
                closeHeld?.let { held -> withContext(NonCancellable) { held.await() } }
            }
            override fun lockVault() {
                calls += "lockVault"
                vault.value = false
            }
            override fun presenceStarted() {
                calls += "presenceStarted"
            }
            override fun presenceStopped(nowMs: Long, vaultOpen: Boolean) {
                calls += "presenceStopped:$nowMs:$vaultOpen"
            }
            override fun presenceAutoLock(policy: AutoLockPolicy) {
                calls += "autoLock:$policy"
            }
            override suspend fun armNfc() {
                calls += "armNfc"
            }
            override fun disarmNfc(readiness: NfcApduGate.Readiness) {
                calls += "disarmNfc:$readiness"
            }
        }
        val host = HostController(
            scope = scope,
            effects = effects,
            route = route,
            deviceSecure = secure,
            vaultOpen = vault,
            wallets = this.wallets,
            autoLock = autoLock.filterNotNull(),
            rosterVersion = roster,
            identity = identity,
            now = { clock },
        )

        init {
            host.bluetoothPermission(permission)
            host.start()
        }

        val state: HostState get() = host.state.value

        fun coordinatorCalls() = calls.filter { it == "closeForLock" || it.startsWith("bootstrap") }
        val route: HostRoute get() = host.state.value.route
    }

    private fun card(fill: Byte = 7) =
        HostCardUri.HostCard(
            ByteArray(HostCardUri.STATIC_SIZE) { fill },
            ByteArray(HostCardUri.TOKEN_SIZE) { 1 },
            emptyList(),
        )

    // ---- the gates ----------------------------------------------------------------------------------------

    @Test
    fun `the gates follow the device, the wallets and the vault, in that order`() {
        assertEquals(HostGate.DEVICE_LOCK_REQUIRED, Rig(wallets = 0, secure = false, open = false).state.gate)
        assertEquals(HostGate.ONBOARDING, Rig(wallets = 0, secure = true, open = false).state.gate)
        // A provisioned device had a lock at seal time; the device-lock gate is for an unprovisioned one only.
        assertEquals(HostGate.LOCKED, Rig(wallets = 1, secure = false, open = false).state.gate)
        assertEquals(HostGate.WORKSPACE, Rig(wallets = 1, open = true).state.gate)
        // An unprovisioned device is never locked, whatever the vault says.
        assertFalse(Rig(wallets = 0, open = false).state.locked)
    }

    @Test
    fun `the gate moves with the vault and the wallet list`() {
        val rig = Rig(wallets = 0, open = false)
        rig.wallets.value = listOf("w")
        assertEquals("a wallet stored with no commit in flight drops onboarding", HostGate.LOCKED, rig.state.gate)
        rig.vault.value = true
        assertEquals(HostGate.WORKSPACE, rig.state.gate)
        rig.vault.value = false
        assertEquals(HostGate.LOCKED, rig.state.gate)
    }

    // ---- the first run -------------------------------------------------------------------------------------

    /** A first run whose commit has stored its wallet and opened the vault, its onboarding not yet ended. */
    private fun firstRunCommitted(): Rig {
        val rig = Rig(wallets = 0, open = false)
        rig.host.onboardingCommitStarted()
        rig.wallets.value = listOf("w")
        rig.vault.value = true
        return rig
    }

    @Test
    fun `the first run's own store and vault open keep the onboarding, unprovisioned, until the flow ends`() {
        val rig = Rig(wallets = 0, open = false)
        rig.host.onboardingCommitStarted()
        rig.wallets.value = listOf("w")
        assertEquals("the store alone does not lock", HostGate.ONBOARDING, rig.state.gate)
        rig.vault.value = true
        assertEquals("the open vault alone does not land", HostGate.ONBOARDING, rig.state.gate)
        assertFalse("nothing is locked", rig.state.locked)
        assertFalse("no responder before the landing", rig.state.responderRuns)
        assertEquals(NfcApduGate.Readiness.LOCKED, rig.state.nfcReadiness)
        rig.host.stopped()
        assertEquals("no auto-lock clock under the onboarding", 0L, rig.route.backgroundedAt)
    }

    @Test
    fun `the first run's end lands on Wallets with the vault open`() {
        val rig = firstRunCommitted()
        rig.host.onboardingEnded(WorkspaceTab.WALLETS)
        assertEquals(HostGate.WORKSPACE, rig.state.gate)
        assertEquals(RootScreen.Wallets, rig.route.root)
        assertTrue("the vault stays open", rig.vault.value)
        assertTrue(rig.calls.none { it == "lockVault" })
    }

    @Test
    fun `the first run's end after "Pair a desktop" lands on the Devices tab`() {
        val rig = firstRunCommitted()
        rig.host.onboardingEnded(WorkspaceTab.DEVICES)
        assertEquals(HostGate.WORKSPACE, rig.state.gate)
        assertEquals(RootScreen.Pairing, rig.route.root)
        assertEquals(WorkspaceTab.DEVICES, rig.state.selectedTab)
    }

    /** A first run whose flow shows its stored wallet, "Wallet ready", not left yet. */
    private fun firstRunReady(): Rig = firstRunCommitted().also { it.host.onboardingStored() }

    @Test
    fun `a stored first run keeps the onboarding's last step, and the coordinator is set up behind it`() {
        val rig = firstRunReady()
        assertEquals(HostGate.ONBOARDING, rig.state.gate)
        assertEquals(
            listOf("bootstrap:pw", "journal:pw"),
            rig.calls.filter { it.startsWith("bootstrap") || it.startsWith("journal") },
        )
        assertFalse("no responder behind it", rig.state.responderRuns)
        assertEquals(NfcApduGate.Readiness.LOCKED, rig.state.nfcReadiness)
        rig.host.onboardingEnded(WorkspaceTab.DEVICES)
        assertEquals(HostGate.WORKSPACE, rig.state.gate)
        assertEquals(RootScreen.Pairing, rig.route.root)
        rig.host.onboardingEnded(WorkspaceTab.WALLETS)
        assertEquals("a second press lands nowhere else", RootScreen.Pairing, rig.route.root)
    }

    @Test
    fun `a lock on the last step shows the lock, never the onboarding again`() {
        val rig = firstRunReady()
        rig.host.lockNow()
        assertEquals(HostGate.LOCKED, rig.state.gate)
        rig.vault.value = true
        assertEquals("the unlock opens the workspace", HostGate.WORKSPACE, rig.state.gate)
    }

    @Test
    fun `the auto-lock runs on the last step as in the workspace`() {
        val rig = firstRunReady()
        rig.host.stopped()
        assertTrue("presenceStopped:100000:true" in rig.calls)
        rig.clock += 61_000L
        rig.host.started(deviceSecure = true)
        assertEquals(HostGate.LOCKED, rig.state.gate)
    }

    @Test
    fun `a wallet stored while away starts the auto-lock clock then`() {
        val rig = firstRunCommitted()
        rig.host.stopped()
        rig.host.onboardingStored()
        assertEquals(100_000L, rig.route.backgroundedAt)
        assertTrue("presenceStopped:100000:true" in rig.calls)
    }

    @Test
    fun `a wallet stored with the vault closed meanwhile shows the lock`() {
        val rig = firstRunCommitted()
        rig.host.lockNow()
        rig.host.onboardingStored()
        assertEquals(HostGate.LOCKED, rig.state.gate)
    }

    @Test
    fun `a store said outside a first run's commit changes nothing`() {
        val rig = Rig(wallets = 1, open = true)
        rig.host.onboardingStored()
        assertEquals(HostGate.WORKSPACE, rig.state.gate)
    }

    @Test
    fun `a first run that lands away starts the auto-lock clock`() {
        val rig = firstRunCommitted()
        rig.host.stopped()
        rig.host.onboardingEnded(WorkspaceTab.WALLETS)
        assertEquals(100_000L, rig.route.backgroundedAt)
        assertTrue("presenceStopped:100000:true" in rig.calls)
    }

    @Test
    fun `a first run's landing with the vault closed locks, never the workspace`() {
        val rig = Rig(wallets = 0, open = false)
        rig.host.onboardingCommitStarted()
        rig.wallets.value = listOf("w")
        rig.host.onboardingEnded(WorkspaceTab.DEVICES)
        assertEquals(HostGate.LOCKED, rig.state.gate)
        rig.vault.value = true
        assertEquals("the unlock comes back to the landing", RootScreen.Pairing, rig.route.root)
    }

    @Test
    fun `a first-run commit that ends after its store without landing locks the vault`() {
        val rig = firstRunCommitted()
        rig.host.onboardingEnded(null)
        assertTrue("lockVault" in rig.calls)
        assertFalse(rig.vault.value)
        assertEquals(HostGate.LOCKED, rig.state.gate)
    }

    @Test
    fun `a first-run commit that fails before its store keeps the onboarding, and the retry's store is held`() {
        val rig = Rig(wallets = 0, open = false)
        rig.host.onboardingCommitStarted()
        rig.host.onboardingEnded(null)
        assertEquals(HostGate.ONBOARDING, rig.state.gate)
        assertTrue(rig.calls.none { it == "lockVault" })
        rig.host.onboardingCommitStarted()
        rig.wallets.value = listOf("w")
        assertEquals("the retry's store is held too", HostGate.ONBOARDING, rig.state.gate)
    }

    @Test
    fun `the first run's coordinator setup waits for the flow's end, never beside its wallet-session open`() {
        val rig = firstRunCommitted()
        assertTrue("nothing derives while the commit opens its wallet", rig.calls.none { it.startsWith("bootstrap") })
        assertTrue(rig.calls.none { it.startsWith("journal") })
        rig.host.onboardingEnded(WorkspaceTab.DEVICES)
        assertEquals(listOf("bootstrap:pw", "journal:pw"), rig.calls.filter { it.startsWith("bootstrap") || it.startsWith("journal") })
    }

    @Test
    fun `a first-run commit that ends after its store without landing never sets up the coordinator`() {
        val rig = firstRunCommitted()
        rig.host.onboardingEnded(null)
        assertTrue(rig.calls.none { it.startsWith("bootstrap") || it.startsWith("journal") })
    }

    @Test
    fun `a first-run commit that fails before its store releases the hold`() {
        val rig = Rig(wallets = 0, open = false)
        rig.host.onboardingCommitStarted()
        rig.host.onboardingEnded(null)
        rig.wallets.value = listOf("w")
        assertEquals("a store with no commit in flight is not held", HostGate.LOCKED, rig.state.gate)
    }

    @Test
    fun `a relock under the held onboarding lands on the lock`() {
        val rig = firstRunCommitted()
        rig.host.lockNow()
        assertEquals(HostGate.ONBOARDING, rig.state.gate)
        rig.host.onboardingEnded(WorkspaceTab.WALLETS)
        assertEquals(HostGate.LOCKED, rig.state.gate)
    }

    @Test
    fun `a new activity after a first run's store starts locked`() {
        // A process death mid-commit: the wallet is persisted, the vault session is not.
        assertEquals(HostGate.LOCKED, Rig(wallets = 1, open = false).state.gate)
    }

    @Test
    fun `adding a wallet later holds nothing, and an onboarding end changes nothing`() {
        val rig = Rig(wallets = 1, open = true, route = HostRoute(root = RootScreen.AddWallet))
        rig.host.onboardingCommitStarted()
        rig.wallets.value = listOf("w0", "w1")
        assertEquals(HostGate.WORKSPACE, rig.state.gate)
        assertEquals(RootScreen.AddWallet, rig.route.root)
        rig.host.onboardingEnded(null)
        rig.host.onboardingEnded(WorkspaceTab.DEVICES)
        assertEquals(RootScreen.AddWallet, rig.route.root)
        assertTrue(rig.calls.none { it == "lockVault" })
        rig.host.showWallets()
        assertEquals(RootScreen.Wallets, rig.route.root)
        rig.host.lockNow()
        assertEquals("a relock in the workspace still locks", HostGate.LOCKED, rig.state.gate)
    }

    @Test
    fun `a screen lock set in Settings is seen on the next start`() {
        val rig = Rig(wallets = 0, secure = false, open = false)
        rig.host.started(deviceSecure = true)
        assertEquals(HostGate.ONBOARDING, rig.state.gate)
    }

    // ---- the lock ------------------------------------------------------------------------------------------

    @Test
    fun `a lock returns a session screen to the last tab and drops every card route`() {
        val rig = Rig()
        rig.host.selectTab(WorkspaceTab.DEVICES)
        rig.host.syncWithBle("aa", "s-uuid", "p-uuid", card())
        assertEquals(RootScreen.BleSession, rig.route.root)
        rig.vault.value = false
        assertEquals(RootScreen.Pairing, rig.route.root)
        assertNull(rig.route.syncTarget)
        assertNull(rig.route.bleSessionUuid)
        assertNull(rig.route.returnTo)
        // The pair-again shape and the card are not route state the lock drops.
        assertEquals("p-uuid", rig.route.bleSessionPairUuid)
        assertEquals(savedCard(card()), rig.route.pairingCard)
    }

    @Test
    fun `a lock keeps a screen that owns no link and forgets where it was opened from`() {
        val rig = Rig()
        rig.host.openMenu(HomeDestination.Settings)
        assertEquals(RootScreen.Wallets, rig.route.returnTo)
        rig.vault.value = false
        assertEquals(RootScreen.Settings, rig.route.root)
        assertNull(rig.route.returnTo)
    }

    @Test
    fun `the journal opens from the menu, lights no tab, returns where it was opened from, and is kept across a lock`() {
        val rig = Rig()
        rig.host.selectTab(WorkspaceTab.DEVICES)
        rig.host.openMenu(HomeDestination.Journal)
        assertEquals(RootScreen.Journal, rig.route.root)
        assertNull("the journal belongs to no tab", rig.host.state.value.selectedTab)
        assertEquals(WorkspaceTab.DEVICES, rig.route.lastTab)
        assertEquals("marked as the screen shown", HomeDestination.Journal, rig.host.state.value.currentDestination)
        rig.vault.value = false
        assertEquals(RootScreen.Journal, rig.route.root)
        rig.vault.value = true
        rig.host.backToWorkspace()
        assertEquals(RootScreen.Pairing, rig.route.root)
        assertEquals(WorkspaceTab.DEVICES, rig.state.selectedTab)
        rig.host.openMenu(HomeDestination.Settings)
        assertNull("nor does Settings", rig.state.selectedTab)
        rig.host.openMenu(HomeDestination.WaitForDesktop)
        assertEquals(RootScreen.BleScheduled, rig.route.root)
        assertNull("nor does the findable view", rig.state.selectedTab)
        assertEquals(WorkspaceTab.DEVICES, rig.route.lastTab)
    }

    @Test
    fun `a lock keeps a screen that owns no link, and clears the arrival flags under it`() {
        val rig = Rig()
        rig.host.pairNew(card())
        assertTrue(rig.route.pairingAutoQr)
        rig.vault.value = false
        assertEquals(RootScreen.Pairing, rig.route.root)
        assertFalse("an arrival flag outliving the lock starts a pairing nobody asked for", rig.route.pairingAutoQr)
    }

    @Test
    fun `the QR session is left on a lock as well`() {
        val rig = Rig()
        rig.host.syncWith("aa", card())
        rig.vault.value = false
        assertEquals(RootScreen.Wallets, rig.route.root)
        assertFalse(rig.route.sessionAfterPairing)
    }

    @Test
    fun `a lock that ends a live QR session says so on the tab the unlock comes back to`() {
        val rig = Rig()
        rig.host.selectTab(WorkspaceTab.SCAN)
        rig.host.syncWith("aa", card())
        rig.host.qrSessionLive(true)
        rig.vault.value = false
        assertEquals(RootScreen.ScanDesktop, rig.route.root)
        assertEquals(StallNotice.LOCK_ENDED_QR_SESSION, rig.route.stallNotice)
        assertFalse(rig.route.qrSessionLive)
        rig.host.qrSessionLive(false) // the screen's own report as it goes
        rig.vault.value = true
        assertEquals("the unlock finds it", StallNotice.LOCK_ENDED_QR_SESSION, rig.route.stallNotice)
        rig.host.selectTab(WorkspaceTab.DEVICES)
        assertNull("the next screen change drops it", rig.route.stallNotice)
    }

    @Test
    fun `a lock over a QR session that had already ended, or never opened, says nothing`() {
        val ended = Rig()
        ended.host.selectTab(WorkspaceTab.SCAN)
        ended.host.syncWith("aa", card())
        ended.host.qrSessionLive(true)
        ended.host.qrSessionLive(false)
        ended.vault.value = false
        assertNull(ended.route.stallNotice)

        val notOpened = Rig()
        notOpened.host.syncWith("aa", card())
        notOpened.vault.value = false
        assertNull(notOpened.route.stallNotice)
    }

    @Test
    fun `a lock over a QR screen with an unconfirmed signature sends the person to the desktop, live or ended`() {
        for (live in listOf(true, false)) {
            val rig = Rig()
            rig.host.selectTab(WorkspaceTab.SCAN)
            rig.host.syncWith("aa", card())
            rig.host.qrSessionLive(live, signatureUnconfirmed = true)
            assertNull("the screen says it itself", rig.route.stallNotice)
            rig.vault.value = false
            assertEquals(RootScreen.ScanDesktop, rig.route.root)
            assertEquals("live $live", StallNotice.SIGNED_THEN_LOST, rig.route.stallNotice)
            assertFalse(rig.route.qrSignatureUnconfirmed)
            rig.host.qrSessionLive(false) // the screen's own report as it goes
            rig.vault.value = true
            assertEquals("the unlock finds it, live $live", StallNotice.SIGNED_THEN_LOST, rig.route.stallNotice)
            rig.vault.value = false
            assertEquals("a second lock keeps it", StallNotice.SIGNED_THEN_LOST, rig.route.stallNotice)
            rig.vault.value = true
            rig.host.selectTab(WorkspaceTab.DEVICES)
            assertNull("the next screen change drops it", rig.route.stallNotice)
        }
    }

    @Test
    fun `a QR screen whose signature is confirmed, or left before the lock, warns of nothing`() {
        val confirmed = Rig()
        confirmed.host.syncWith("aa", card())
        confirmed.host.qrSessionLive(true, signatureUnconfirmed = true)
        confirmed.host.qrSessionLive(true, signatureUnconfirmed = false)
        confirmed.vault.value = false
        assertEquals(StallNotice.LOCK_ENDED_QR_SESSION, confirmed.route.stallNotice)

        val left = Rig()
        left.host.syncWith("aa", card())
        left.host.qrSessionLive(true, signatureUnconfirmed = true)
        left.host.sessionExit()
        left.vault.value = false
        assertNull(left.route.stallNotice)
    }

    @Test
    fun `an unconfirmed signature restored onto a locked app is warned of`() {
        val saved = HostRoute(root = RootScreen.Session, lastTab = WorkspaceTab.SCAN, qrSignatureUnconfirmed = true)
        val rig = Rig(open = false, route = hostRouteOf(saved.saved()))
        assertEquals(StallNotice.SIGNED_THEN_LOST, rig.route.stallNotice)
        assertFalse(rig.route.qrSignatureUnconfirmed)
    }

    @Test
    fun `a lock that ends an open pairing says so on the pairing screen, and a closed one says nothing`() {
        val rig = Rig()
        rig.host.selectTab(WorkspaceTab.DEVICES)
        rig.host.pairingLinkOpen(true)
        rig.vault.value = false
        assertEquals(RootScreen.Pairing, rig.route.root)
        assertEquals(StallNotice.LOCK_ENDED_PAIRING, rig.route.stallNotice)
        rig.host.pairingLinkOpen(false) // the flow's dispose under the lock gate
        rig.vault.value = true
        assertEquals(StallNotice.LOCK_ENDED_PAIRING, rig.route.stallNotice)

        val idle = Rig()
        idle.host.selectTab(WorkspaceTab.DEVICES)
        idle.vault.value = false
        assertNull(idle.route.stallNotice)
    }

    @Test
    fun `a lock on the wallet choice after a pairing says nothing, since the pairing is recorded`() {
        val rig = Rig()
        rig.host.selectTab(WorkspaceTab.DEVICES)
        rig.host.pairingLinkOpen(true)
        rig.host.walletChoice(true) // the Grant step, which still counts as holding the link
        rig.vault.value = false
        assertEquals(RootScreen.Pairing, rig.route.root)
        assertNull(rig.route.stallNotice)
    }

    @Test
    fun `a route restored onto a locked app is settled before its first frame`() {
        val saved = HostRoute(root = RootScreen.Session, lastTab = WorkspaceTab.SCAN, syncTarget = "aa")
        val rig = Rig(open = false, route = saved)
        assertEquals(RootScreen.ScanDesktop, rig.route.root)
        assertNull(rig.route.syncTarget)
    }

    @Test
    fun `lock now closes the vault`() {
        val rig = Rig()
        rig.host.lockNow()
        assertTrue("lockVault" in rig.calls)
        assertEquals(HostGate.LOCKED, rig.state.gate)
    }

    @Test
    fun `a lock clears the Wallets question the host keeps, and nothing else does`() {
        val rig = Rig()
        rig.host.walletQuestion.question = WalletDialog.Delete("w0")
        rig.host.selectTab(WorkspaceTab.DEVICES)
        rig.host.selectTab(WorkspaceTab.WALLETS)
        assertEquals(WalletDialog.Delete("w0"), rig.host.walletQuestion.question)
        rig.host.lockNow()
        assertNull(rig.host.walletQuestion.question)
    }

    @Test
    fun `a lock drops the Scan answer the host keeps, and a tab switch does not`() {
        val rig = Rig()
        val shown = ScanDesktopController.Stage.Showing("airnox-vault://hello", null, null)
        rig.host.scanAnswer.answer = shown
        rig.host.selectTab(WorkspaceTab.DEVICES)
        rig.host.selectTab(WorkspaceTab.SCAN)
        assertSame(shown, rig.host.scanAnswer.answer)
        rig.host.lockNow()
        assertNull(rig.host.scanAnswer.answer)
    }

    @Test
    fun `an answer latched while the lock's close runs is dropped before the workspace shows again`() {
        val rig = Rig()
        rig.host.lockNow()
        // The Scan screen stays composed until the gate swaps it, so its latch can land after the lock's clear.
        rig.host.scanAnswer.answer = ScanDesktopController.Stage.Showing("airnox-vault://hello", null, null)
        rig.vault.value = true
        assertEquals(HostGate.WORKSPACE, rig.state.gate)
        assertNull(rig.host.scanAnswer.answer)
    }

    @Test
    fun `a lock while the unlock's bootstrap still runs locks at once and says what it ended`() {
        val release = CompletableDeferred<Unit>()
        val rig = Rig(open = false).apply { held = release; nonCancellable = true }
        rig.vault.value = true
        rig.host.selectTab(WorkspaceTab.SCAN)
        rig.host.syncWith("aa", card())
        rig.host.qrSessionLive(true)
        rig.host.walletQuestion.question = WalletDialog.Delete("w0")
        rig.vault.value = false
        assertEquals("the gate does not wait for the bootstrap", HostGate.LOCKED, rig.state.gate)
        assertEquals(StallNotice.LOCK_ENDED_QR_SESSION, rig.route.stallNotice)
        assertNull(rig.host.walletQuestion.question)
        rig.host.qrSessionLive(false) // the screen's open fails on the wiped password
        assertEquals("the teardown still waits for the bootstrap", listOf("closeForLock"), rig.coordinatorCalls())
        release.complete(Unit)
        assertEquals(listOf("closeForLock", "bootstrap:pw", "closeForLock"), rig.coordinatorCalls())
        assertEquals(StallNotice.LOCK_ENDED_QR_SESSION, rig.route.stallNotice)

        val pairing = Rig(open = false).apply { held = CompletableDeferred(); nonCancellable = true }
        pairing.vault.value = true
        pairing.host.selectTab(WorkspaceTab.DEVICES)
        pairing.host.pairingLinkOpen(true)
        pairing.vault.value = false
        assertEquals(HostGate.LOCKED, pairing.state.gate)
        assertEquals(StallNotice.LOCK_ENDED_PAIRING, pairing.route.stallNotice)
    }

    @Test
    fun `an unlock that lands while the lock waits for a bootstrap opens only after the teardown`() {
        val release = CompletableDeferred<Unit>()
        val rig = Rig(open = false).apply { held = release; nonCancellable = true }
        rig.vault.value = true
        rig.vault.value = false
        rig.vault.value = true
        assertEquals("not open while the earlier bootstrap runs", HostGate.LOCKED, rig.state.gate)
        release.complete(Unit)
        assertEquals(HostGate.WORKSPACE, rig.state.gate)
        assertEquals(
            listOf("closeForLock", "bootstrap:pw", "closeForLock", "bootstrap:pw"),
            rig.coordinatorCalls(),
        )
    }

    @Test
    fun `an unlock that lands while the lock's teardown runs opens only after it`() {
        val release = CompletableDeferred<Unit>()
        val rig = Rig().apply { closeHeld = release }
        rig.vault.value = false
        rig.vault.value = true
        assertEquals("not open under the running teardown", HostGate.LOCKED, rig.state.gate)
        assertEquals(listOf("bootstrap:pw", "closeForLock"), rig.coordinatorCalls())
        release.complete(Unit)
        assertEquals(HostGate.WORKSPACE, rig.state.gate)
        assertEquals(listOf("bootstrap:pw", "closeForLock", "bootstrap:pw"), rig.coordinatorCalls())
    }

    @Test
    fun `a desktop paired or removed drops the held Scan answer`() {
        val rig = Rig()
        val shown = ScanDesktopController.Stage.Showing("airnox-vault://hello", "aa", "Desk")
        rig.host.scanAnswer.answer = shown
        rig.identity.value = "id" // not a roster change
        assertSame(shown, rig.host.scanAnswer.answer)
        rig.roster.value = 1
        assertNull(rig.host.scanAnswer.answer)
    }

    // ---- the bar and the menu ------------------------------------------------------------------------------

    @Test
    fun `a tab under a root becomes the last tab, a menu screen keeps the one before`() {
        val rig = Rig()
        rig.host.selectTab(WorkspaceTab.SCAN)
        assertEquals(WorkspaceTab.SCAN, rig.route.lastTab)
        rig.host.openMenu(HomeDestination.Settings)
        assertEquals(RootScreen.Settings, rig.route.root)
        assertEquals(WorkspaceTab.SCAN, rig.route.lastTab)
        assertNull("a menu screen lights none", rig.state.selectedTab)
        rig.host.addWallet()
        assertEquals(RootScreen.AddWallet, rig.route.root)
        assertEquals("a screen under no tab the menu does not open lights the last one", WorkspaceTab.SCAN, rig.state.selectedTab)
    }

    @Test
    fun `a tab to another section navigates and clears the card routes`() {
        val rig = Rig()
        rig.host.openMenu(HomeDestination.Settings)
        rig.host.pairNewBle("p-uuid", card())
        rig.host.selectTab(WorkspaceTab.WALLETS)
        assertEquals(RootScreen.Wallets, rig.route.root)
        assertFalse(rig.route.pairingAutoBle)
        assertNull(rig.route.blePairUuid)
        assertNull(rig.route.returnTo)
    }

    @Test
    fun `the lit tab pops to its top and clears nothing`() {
        val rig = Rig()
        rig.host.pairNewBle("p-uuid", card())
        rig.host.selectTab(WorkspaceTab.DEVICES)
        assertEquals(RootScreen.Pairing, rig.route.root)
        assertEquals(1, rig.route.popToRootSignal)
        // A tap on the lit Devices tab during a card arrival must not clear the route under the opening pairing.
        assertTrue(rig.route.pairingAutoBle)
        assertEquals("p-uuid", rig.route.blePairUuid)
        rig.host.selectTab(WorkspaceTab.DEVICES)
        assertEquals("every tap is seen, not only the first", 2, rig.route.popToRootSignal)
    }

    @Test
    fun `a menu entry returns to the screen it was opened from`() {
        val rig = Rig()
        rig.host.selectTab(WorkspaceTab.SCAN)
        rig.host.openMenu(HomeDestination.WaitForDesktop)
        assertEquals(RootScreen.BleScheduled, rig.route.root)
        assertEquals(RootScreen.ScanDesktop, rig.route.returnTo)
        rig.host.backToWorkspace()
        assertEquals(RootScreen.ScanDesktop, rig.route.root)
        assertNull(rig.route.returnTo)
    }

    @Test
    fun `a menu entry clears the card routes`() {
        val rig = Rig()
        rig.host.syncWith("aa", card())
        rig.host.openMenu(HomeDestination.Settings)
        assertNull(rig.route.syncTarget)
        assertEquals(RootScreen.Session, rig.route.returnTo)
    }

    @Test
    fun `back with nowhere recorded goes to the last tab`() {
        val rig = Rig()
        rig.host.selectTab(WorkspaceTab.DEVICES)
        rig.host.openWallet("wi:1")
        rig.host.backToWorkspace()
        assertEquals(RootScreen.Wallets, rig.route.root)
    }

    @Test
    fun `the drawer marks Settings while it is the screen`() {
        val rig = Rig()
        rig.host.openMenu(HomeDestination.Settings)
        assertEquals(HomeDestination.Settings, rig.state.currentDestination)
    }

    @Test
    fun `wallets open their chains, add and finish`() {
        val rig = Rig()
        rig.host.openWallet("wi:2")
        assertEquals(RootScreen.Addresses, rig.route.root)
        assertEquals("wi:2", rig.route.addressWalletId)
        rig.host.addWallet()
        assertEquals(RootScreen.AddWallet, rig.route.root)
        rig.host.showWallets()
        assertEquals(RootScreen.Wallets, rig.route.root)
    }

    // ---- the card routes -----------------------------------------------------------------------------------

    @Test
    fun `a known desktop's card opens the QR session pinned to its static`() {
        val rig = Rig()
        rig.host.syncWith("aa", card())
        assertEquals(RootScreen.Session, rig.route.root)
        assertEquals("aa", rig.route.syncTarget)
        assertFalse(rig.route.sessionAfterPairing)
        assertEquals(savedCard(card()), rig.route.pairingCard)
    }

    @Test
    fun `an unknown desktop's card opens the pairing on its transport`() {
        val rig = Rig()
        rig.host.pairNew(card(1))
        assertEquals(RootScreen.Pairing, rig.route.root)
        assertTrue(rig.route.pairingAutoQr)
        assertEquals(savedCard(card(1)), rig.route.pairingCard)
        rig.host.pairNewBle("p-uuid", card(2))
        assertTrue(rig.route.pairingAutoBle)
        assertEquals("p-uuid", rig.route.blePairUuid)
        assertEquals(savedCard(card(2)), rig.route.pairingCard)
        rig.host.pairNewNfc(card(3))
        assertTrue(rig.route.pairingAutoNfc)
        assertEquals(savedCard(card(3)), rig.route.pairingCard)
    }

    @Test
    fun `a known desktop's Bluetooth card opens the BLE session in its window`() {
        val rig = Rig()
        rig.host.syncWithBle("aa", "s-uuid", "p-uuid", card())
        assertEquals(RootScreen.BleSession, rig.route.root)
        assertEquals("aa", rig.route.syncTarget)
        assertEquals("s-uuid", rig.route.bleSessionUuid)
        assertEquals("p-uuid", rig.route.bleSessionPairUuid)
    }

    @Test
    fun `an arrival consumed drops the three flags and keeps the rest`() {
        val rig = Rig()
        rig.host.pairNewBle("p-uuid", card())
        rig.host.pairNewNfc(card())
        rig.host.pairNew(card())
        rig.host.autoStartConsumed()
        assertFalse(rig.route.pairingAutoQr)
        assertFalse(rig.route.pairingAutoBle)
        assertFalse(rig.route.pairingAutoNfc)
        assertEquals("p-uuid", rig.route.blePairUuid)
        assertEquals(RootScreen.Pairing, rig.route.root)
    }

    @Test
    fun `after a QR grant the session is pinned to the desktop just paired`() {
        val rig = Rig()
        rig.host.syncWithBle("old", "s-uuid", "p-uuid", card())
        rig.host.syncNow(PairingTransport.QR, "bb")
        assertEquals(RootScreen.Session, rig.route.root)
        assertNull("the session lights no tab, as the Bluetooth one's findable view does", rig.state.selectedTab)
        assertEquals("bb", rig.route.syncTarget)
        assertTrue(rig.route.sessionAfterPairing)
        assertNull(rig.route.bleSessionUuid)
        assertNull(rig.route.bleSessionPairUuid)
    }

    @Test
    fun `after a Bluetooth grant the card-free responder waits, pinned to nobody`() {
        val rig = Rig()
        rig.host.selectTab(WorkspaceTab.DEVICES)
        rig.host.syncNow(PairingTransport.BLE, "bb")
        assertEquals(RootScreen.BleScheduled, rig.route.root)
        assertNull("the findable view lights no tab", rig.state.selectedTab)
        assertEquals(WorkspaceTab.DEVICES, rig.route.lastTab)
        assertNull(rig.route.syncTarget)
        assertFalse(rig.route.sessionAfterPairing)
    }

    @Test
    fun `leaving the QR session drops its desktop and returns`() {
        val rig = Rig()
        rig.host.selectTab(WorkspaceTab.SCAN)
        rig.host.syncNow(PairingTransport.QR, "bb")
        rig.host.sessionExit()
        assertEquals(RootScreen.ScanDesktop, rig.route.root)
        assertNull(rig.route.syncTarget)
        assertFalse(rig.route.sessionAfterPairing)
    }

    @Test
    fun `a stalled operation goes back with its notice, kept across a recreation and dropped by the next screen`() {
        val rig = Rig()
        rig.host.selectTab(WorkspaceTab.SCAN)
        rig.host.syncNow(PairingTransport.QR, "bb")
        rig.host.operationStalled(StallNotice.SESSION_ENDED)
        assertEquals(RootScreen.ScanDesktop, rig.route.root)
        assertNull(rig.route.syncTarget)
        assertFalse(rig.route.sessionAfterPairing)
        assertEquals(StallNotice.SESSION_ENDED, rig.route.stallNotice)
        assertEquals(rig.route, hostRouteOf(rig.route.saved()))
        rig.host.scanLinkOpen(true) // the screen reporting its link is no screen change
        assertEquals(StallNotice.SESSION_ENDED, rig.route.stallNotice)
        rig.host.selectTab(WorkspaceTab.WALLETS)
        assertNull(rig.route.stallNotice)
    }

    @Test
    fun `a stalled BLE session drops its card route on the way back`() {
        val rig = Rig()
        rig.host.selectTab(WorkspaceTab.DEVICES)
        rig.host.syncNow(PairingTransport.BLE, "bb")
        rig.host.operationStalled(StallNotice.SYNC_NOT_STARTED)
        assertEquals(RootScreen.Pairing, rig.route.root)
        assertNull(rig.route.bleSessionUuid)
        assertEquals(StallNotice.SYNC_NOT_STARTED, rig.route.stallNotice)
    }

    @Test
    fun `the sync a grant asked for over BLE waits until a desktop starts it`() {
        val rig = Rig()
        rig.host.selectTab(WorkspaceTab.DEVICES)
        rig.host.syncNow(PairingTransport.QR, "bb")
        assertFalse(rig.route.syncAfterGrant)
        rig.host.selectTab(WorkspaceTab.DEVICES)
        rig.host.syncNow(PairingTransport.BLE, "bb")
        assertEquals(RootScreen.BleScheduled, rig.route.root)
        assertTrue(rig.route.syncAfterGrant)
        assertEquals(rig.route, hostRouteOf(rig.route.saved()))
        rig.host.syncStarted()
        assertFalse(rig.route.syncAfterGrant)
        rig.host.syncNotStarted() // a started sync is not a stall
        assertEquals(RootScreen.BleScheduled, rig.route.root)
        assertNull(rig.route.stallNotice)
    }

    @Test
    fun `a sync no desktop started goes back with its notice, once`() {
        val rig = Rig()
        rig.host.selectTab(WorkspaceTab.DEVICES)
        rig.host.syncNow(PairingTransport.BLE, "bb")
        rig.host.syncNotStarted()
        assertEquals(RootScreen.Pairing, rig.route.root)
        assertFalse(rig.route.syncAfterGrant)
        assertEquals(StallNotice.SYNC_NOT_STARTED, rig.route.stallNotice)
        rig.host.syncNotStarted()
        assertEquals(RootScreen.Pairing, rig.route.root)
    }

    @Test
    fun `leaving the card-free screen drops the wait for the grant's sync`() {
        val rig = Rig()
        rig.host.selectTab(WorkspaceTab.DEVICES)
        rig.host.syncNow(PairingTransport.BLE, "bb")
        rig.host.selectTab(WorkspaceTab.WALLETS)
        assertFalse(rig.route.syncAfterGrant)
        rig.host.syncNotStarted()
        assertEquals(RootScreen.Wallets, rig.route.root)
        assertNull(rig.route.stallNotice)
    }

    @Test
    fun `a BLE stall says whether a desktop came at all`() {
        assertEquals(StallNotice.CARD_UNANSWERED, StallNotice.overBluetooth(StallPhase.BLE_CARD_UNANSWERED))
        assertEquals(
            "a live link that asked for nothing",
            StallNotice.IDLE_ENDED,
            StallNotice.overBluetooth(StallPhase.BLE_SESSION_IDLE),
        )
        for (phase in listOf(StallPhase.BLE_LINK_SILENT, StallPhase.BLE_DROPPED)) {
            assertEquals(StallNotice.DESKTOP_UNREACHABLE, StallNotice.overBluetooth(phase))
        }
    }

    @Test
    fun `a BLE stall after a released signature sends the person to the desktop, not to sign again`() {
        for (phase in listOf(StallPhase.BLE_LINK_SILENT, StallPhase.BLE_DROPPED)) {
            assertEquals(StallNotice.SIGNED_THEN_LOST, StallNotice.overBluetooth(phase, releasedSignature = true))
        }
        assertEquals(
            "a live link that asked for nothing more says so",
            StallNotice.IDLE_ENDED,
            StallNotice.overBluetooth(StallPhase.BLE_SESSION_IDLE, releasedSignature = true),
        )
        assertEquals(R.string.session_end_signed_then_lost, StallNotice.SIGNED_THEN_LOST.message)
    }

    @Test
    fun `the signed-then-lost notice survives a recreation`() {
        val rig = Rig()
        rig.host.operationStalled(StallNotice.SIGNED_THEN_LOST)
        val restored = hostRouteOf(rig.route.saved())
        assertEquals(StallNotice.SIGNED_THEN_LOST, restored.stallNotice)
    }

    @Test
    fun `the forgotten desktop over QR opens the QR pairing`() {
        val rig = Rig()
        rig.host.syncNow(PairingTransport.QR, "bb")
        rig.host.sessionPairAgain()
        assertEquals(RootScreen.Pairing, rig.route.root)
        assertTrue(rig.route.pairingAutoQr)
        assertNull(rig.route.syncTarget)
        assertFalse(rig.route.sessionAfterPairing)
    }

    @Test
    fun `leaving the BLE session drops its window and returns`() {
        val rig = Rig()
        rig.host.syncWithBle("aa", "s-uuid", "p-uuid", card())
        rig.host.bleSessionExit()
        assertEquals(RootScreen.Wallets, rig.route.root)
        assertNull(rig.route.syncTarget)
        assertNull(rig.route.bleSessionUuid)
        assertNull(rig.route.bleSessionPairUuid)
    }

    @Test
    fun `an ended BLE session waits again as the card-free responder`() {
        val rig = Rig()
        rig.host.syncWithBle("aa", "s-uuid", "p-uuid", card())
        rig.host.findableAgain()
        assertEquals(RootScreen.BleScheduled, rig.route.root)
        assertNull("the findable view lights no tab", rig.state.selectedTab)
        assertNull(rig.route.syncTarget)
        assertNull(rig.route.bleSessionUuid)
        assertNull(rig.route.bleSessionPairUuid)
    }

    @Test
    fun `the forgotten desktop over Bluetooth advertises the same card's pair-me shape`() {
        val rig = Rig()
        rig.host.syncWithBle("aa", "s-uuid", "p-uuid", card())
        rig.host.bleSessionPairAgain("p-uuid")
        assertEquals(RootScreen.Pairing, rig.route.root)
        assertTrue(rig.route.pairingAutoBle)
        assertEquals("p-uuid", rig.route.blePairUuid)
        assertNull(rig.route.syncTarget)
        assertNull(rig.route.bleSessionUuid)
        assertNull(rig.route.bleSessionPairUuid)
    }

    @Test
    fun `a QR stall after a released signature sends the person to the desktop, not to sign again`() {
        assertEquals(StallNotice.SESSION_ENDED, StallNotice.overQr(releasedSignature = false))
        assertEquals(StallNotice.SIGNED_THEN_LOST, StallNotice.overQr(releasedSignature = true))
    }

    // ---- the card-free screen's last ending ----------------------------------------------------------------

    @Test
    fun `a card-free ending is kept across the background, a lock and the unlock after it`() {
        val rig = Rig()
        rig.host.openMenu(HomeDestination.WaitForDesktop)
        rig.host.responderEnded(R.string.session_end_signed_then_lost)
        assertEquals(KeptEnding.SIGNED_THEN_LOST, rig.route.keptEnding)

        rig.host.stopped()
        rig.clock += 30_000L
        rig.host.started(deviceSecure = true)
        assertEquals("a trip to the background short of the auto-lock", KeptEnding.SIGNED_THEN_LOST, rig.route.keptEnding)

        rig.host.stopped()
        rig.clock += 10 * 60_000L
        rig.host.started(deviceSecure = true)
        assertEquals(HostGate.LOCKED, rig.state.gate)
        assertEquals(RootScreen.BleScheduled, rig.route.root)
        assertEquals("the auto-lock keeps it", KeptEnding.SIGNED_THEN_LOST, rig.route.keptEnding)

        rig.vault.value = true
        assertEquals(HostGate.WORKSPACE, rig.state.gate)
        assertEquals("and the unlock finds it", KeptEnding.SIGNED_THEN_LOST, rig.route.keptEnding)
        assertEquals(rig.route, hostRouteOf(rig.route.saved()))
    }

    @Test
    fun `a card-free ending goes once a session there opens, and the next ending replaces it`() {
        val rig = Rig()
        rig.host.openMenu(HomeDestination.WaitForDesktop)
        rig.host.responderEnded(SessionEnd.IDLE_ENDED)
        assertEquals(KeptEnding.IDLE_ENDED, rig.route.keptEnding)
        rig.host.responderOpened()
        assertNull(rig.route.keptEnding)
        rig.host.responderEnded(SessionEnd.DESKTOP_UNREACHABLE)
        rig.host.responderEnded(R.string.session_end_closed)
        assertEquals(KeptEnding.CLOSED, rig.route.keptEnding)
    }

    @Test
    fun `a card-free ending goes when the person leaves the screen, and does not come back with it`() {
        val leaves = listOf<(HostController) -> Unit>(
            { it.backToWorkspace() },
            { it.selectTab(WorkspaceTab.DEVICES) },
            { it.openMenu(HomeDestination.Settings) },
        )
        for ((i, leave) in leaves.withIndex()) {
            val rig = Rig()
            rig.host.openMenu(HomeDestination.WaitForDesktop)
            rig.host.responderEnded(SessionEnd.SIGNED_THEN_LOST)
            leave(rig.host)
            assertNull("leave #$i", rig.route.keptEnding)
            rig.host.openMenu(HomeDestination.WaitForDesktop)
            assertNull("back on the screen, leave #$i", rig.route.keptEnding)
        }
    }

    @Test
    fun `an ending heard while the person is on another screen is not kept`() {
        val rig = Rig()
        rig.host.responderEnded(SessionEnd.SIGNED_THEN_LOST)
        assertNull(rig.route.keptEnding)
        rig.host.openMenu(HomeDestination.WaitForDesktop)
        assertNull(rig.route.keptEnding)
    }

    @Test
    fun `a card-routed ending is carried to the card-free screen it hands over to, and a lock there drops it`() {
        val rig = Rig()
        rig.host.syncWithBle("aa", "s-uuid", "p-uuid", card())
        rig.host.responderEnded(SessionEnd.BLUETOOTH_OFF_HERE)
        assertEquals(KeptEnding.BLUETOOTH_OFF_HERE, rig.route.keptEnding)
        rig.host.findableAgain()
        assertEquals(RootScreen.BleScheduled, rig.route.root)
        assertEquals(KeptEnding.BLUETOOTH_OFF_HERE, rig.route.keptEnding)

        val locked = Rig()
        locked.host.syncWithBle("aa", "s-uuid", "p-uuid", card())
        locked.host.responderEnded(SessionEnd.BLUETOOTH_OFF_HERE)
        locked.vault.value = false
        assertTrue("the lock left the card-routed screen", locked.route.root != RootScreen.BleSession)
        assertNull(locked.route.keptEnding)
    }

    @Test
    fun `every BLE ending has a name the host can keep, and words no BLE ending uses have none`() {
        val stalls = StallPhase.entries.map<StallPhase, StallPhase?> { it } + null
        for (phase in SapSession.Phase.entries) for (off in listOf(false, true)) for (stall in stalls) {
            for (signed in listOf(false, true)) for (synced in listOf(false, true)) {
                val message = SessionEnd.overBluetooth(phase, off, stall, signed, synced).message
                val kept = KeptEnding.of(message)
                assertEquals("$phase off=$off $stall signed=$signed synced=$synced", message, kept?.message)
            }
        }
        assertEquals(KeptEnding.entries.size, KeptEnding.entries.map { it.message }.toSet().size)
        assertNull(KeptEnding.of(R.string.session_end_unexpected))
    }

    // ---- the responder -------------------------------------------------------------------------------------

    @Test
    fun `the responder runs while armed and stands down for a link of another`() {
        val rig = Rig()
        assertTrue(rig.state.armed)
        rig.host.selectTab(WorkspaceTab.DEVICES)
        rig.host.pairingLinkOpen(true)
        assertFalse(rig.state.armed)
        rig.host.pairingLinkOpen(false)
        rig.host.nfcCardWaits(true)
        assertFalse("the NFC tap step stands the BLE responder down", rig.state.armed)
        rig.host.nfcCardWaits(false)
        rig.host.selectTab(WorkspaceTab.SCAN)
        rig.host.scanLinkOpen(true)
        assertFalse(rig.state.armed)
        assertFalse(rig.state.responderRuns)
    }

    @Test
    fun `the responder waits for the Bluetooth permission and the front`() {
        val rig = Rig(permission = false)
        assertFalse(rig.state.armed)
        rig.host.bluetoothPermission(true)
        assertTrue(rig.state.armed)
        rig.host.stopped()
        assertFalse(rig.state.armed)
        rig.host.started(deviceSecure = true)
        assertTrue(rig.state.armed)
    }

    @Test
    fun `asked for by name the responder runs without the permission, while in front and unlocked`() {
        val rig = Rig(permission = false)
        rig.host.openMenu(HomeDestination.WaitForDesktop)
        assertTrue(rig.state.shown)
        assertTrue(rig.state.responderRuns)
        rig.host.stopped()
        assertFalse(rig.state.shown)
        rig.host.started(deviceSecure = true)
        rig.vault.value = false
        assertFalse(rig.state.shown)
    }

    @Test
    fun `a question brings the responder forward and remembers where the user was`() {
        val rig = Rig()
        rig.host.selectTab(WorkspaceTab.SCAN)
        rig.host.deviceIsAsking(false)
        assertEquals(RootScreen.ScanDesktop, rig.route.root)
        rig.host.deviceIsAsking(true)
        assertEquals(RootScreen.BleScheduled, rig.route.root)
        assertNull("the findable view lights no tab", rig.state.selectedTab)
        assertEquals(RootScreen.ScanDesktop, rig.route.returnTo)
        // Already the screen: nothing to bring forward, and where they were is not overwritten.
        rig.host.deviceIsAsking(true)
        assertEquals(RootScreen.ScanDesktop, rig.route.returnTo)
        rig.host.backToWorkspace()
        assertEquals(RootScreen.ScanDesktop, rig.route.root)
    }

    @Test
    fun `answering a question goes back to a menu screen, not to its tab`() {
        val rig = Rig()
        rig.host.selectTab(WorkspaceTab.SCAN)
        rig.host.openMenu(HomeDestination.Settings)
        rig.host.deviceIsAsking(true)
        assertEquals(RootScreen.Settings, rig.route.returnTo)
        rig.host.backToWorkspace()
        assertEquals(RootScreen.Settings, rig.route.root)
    }

    // ---- the NFC card --------------------------------------------------------------------------------------

    @Test
    fun `the NFC card follows the consent and re-arms on a roster or identity change`() {
        val rig = Rig()
        assertEquals(listOf("armNfc"), rig.calls.filter { it.contains("Nfc") })
        rig.roster.value = 1
        rig.identity.value = "fp"
        assertEquals(3, rig.calls.count { it == "armNfc" })
        rig.host.selectTab(WorkspaceTab.DEVICES)
        rig.host.nfcCardWaits(true)
        assertEquals("the tap step's link IS the card", "armNfc", rig.calls.last { it.contains("Nfc") })
        rig.host.pairingLinkOpen(true)
        assertEquals("disarmNfc:BACKGROUND", rig.calls.last())
        rig.host.pairingLinkOpen(false)
        rig.vault.value = false
        assertEquals("disarmNfc:LOCKED", rig.calls.last())
    }

    @Test
    fun `an open wallet choice on the pairing tells the reader no wallet is chosen yet`() {
        val rig = Rig()
        rig.host.walletChoice(true)
        assertEquals("only on the pairing", "armNfc", rig.calls.last { it.contains("Nfc") })
        rig.host.selectTab(WorkspaceTab.DEVICES)
        assertEquals(RootScreen.Pairing, rig.state.route.root)
        assertEquals("disarmNfc:WALLET_CHOICE", rig.calls.last())
        rig.host.selectTab(WorkspaceTab.WALLETS)
        assertEquals("a flag the flow has not cleared yet holds only on the pairing", "armNfc", rig.calls.last())
        rig.host.selectTab(WorkspaceTab.DEVICES)
        assertEquals("disarmNfc:WALLET_CHOICE", rig.calls.last())
        rig.host.walletChoice(false)
        assertEquals("armNfc", rig.calls.last())
    }

    @Test
    fun `the NFC card stands down in the background`() {
        val rig = Rig()
        rig.host.stopped()
        assertEquals("disarmNfc:BACKGROUND", rig.calls.last { it.contains("Nfc") })
    }

    // ---- the vault and the coordinator ---------------------------------------------------------------------

    @Test
    fun `an open vault bootstraps the coordinator once, a closed one closes the link and the coordinator`() {
        val rig = Rig(open = false)
        assertEquals("a cold start locked closes what may be left", listOf("closeForLock"), rig.coordinatorCalls())
        rig.vault.value = true
        assertTrue("bootstrap:pw" in rig.calls)
        rig.calls.clear()
        rig.ready = true
        rig.vault.value = false
        rig.vault.value = true
        assertEquals(listOf("closeForLock"), rig.coordinatorCalls())
    }

    @Test
    fun `a ready coordinator is not bootstrapped again by a new host`() {
        val first = Rig()
        assertTrue("bootstrap:pw" in first.calls)
        // A recreation: the vault is still open and the identity is up, so the new host leaves it be.
        val second = Rig(ready = true)
        assertTrue(second.calls.none { it.startsWith("bootstrap") })
    }

    @Test
    fun `the journal key opens after the bootstrap, and not again while held`() {
        val rig = Rig(open = false)
        rig.vault.value = true
        assertEquals(listOf("bootstrap:pw", "journal:pw"), rig.calls.filter { it.startsWith("bootstrap") || it.startsWith("journal") })
        // A recreation with the coordinator up but the journal not held (its open failed): the journal is retried.
        val second = Rig(ready = true)
        assertEquals(listOf("journal:pw"), second.calls.filter { it.startsWith("bootstrap") || it.startsWith("journal") })
        val third = Rig(ready = true).apply { journalHeld = true }
        third.calls.clear()
        third.vault.value = false
        third.vault.value = true
        assertTrue(third.calls.none { it.startsWith("journal") })
    }

    @Test
    fun `no password, no bootstrap`() {
        val rig = Rig(open = false, password = null)
        rig.vault.value = true
        assertTrue(rig.calls.none { it.startsWith("bootstrap") || it.startsWith("journal") })
    }

    @Test
    fun `a lock that zero-fills the session's password mid-bootstrap leaves both effects the real one`() {
        val rig = Rig(open = false).apply { lockMidBootstrap = true }
        rig.vault.value = true
        assertEquals(
            listOf("bootstrap:pw", "journal:pw"),
            rig.calls.filter { it.startsWith("bootstrap") || it.startsWith("journal") },
        )
    }

    @Test
    fun `both effects take one copy of the password, wiped once they return`() {
        val rig = Rig(open = false)
        val session = rig.password!!
        rig.vault.value = true
        assertEquals(2, rig.received.size)
        assertTrue("one copy for both effects", rig.received[0] === rig.received[1])
        assertFalse("a copy, not the session's array", rig.received[0] === session)
        assertTrue("the copy is zero-filled", rig.received[0].all { it == '\u0000' })
        assertEquals("the session's array is the session's to wipe", "pw", String(session))
    }

    @Test
    fun `a bootstrap cancelled by a lock wipes its copy`() {
        val rig = Rig(open = false).apply { held = CompletableDeferred() }
        rig.vault.value = true
        val copy = rig.received.single()
        assertEquals("still in use while the bootstrap runs", "pw", String(copy))
        rig.vault.value = false
        assertTrue("closeForLock" in rig.calls)
        assertTrue("the cancelled effect's copy is zero-filled", copy.all { it == '\u0000' })
        assertTrue(rig.calls.none { it.startsWith("bootstrap") || it.startsWith("journal") })
    }

    @Test
    fun `a lock waits for a bootstrap that cannot be cancelled, whose copy holds until it returns`() {
        val release = CompletableDeferred<Unit>()
        val rig = Rig(open = false).apply { held = release; nonCancellable = true }
        rig.vault.value = true
        val copy = rig.received.single()
        rig.vault.value = false
        assertEquals("the running effect still reads the password after the lock edge", "pw", String(copy))
        // The first close is the cold start's, locked.
        assertEquals("not closed under a running bootstrap", listOf("closeForLock"), rig.coordinatorCalls())
        release.complete(Unit)
        assertEquals(listOf("closeForLock", "bootstrap:pw", "closeForLock"), rig.coordinatorCalls())
        assertTrue("the copy is zero-filled once the effect returned", copy.all { it == '\u0000' })
    }

    // ---- the auto-lock -------------------------------------------------------------------------------------

    @Test
    fun `leaving with the vault open starts the clock and the policy decides on return`() {
        val rig = Rig(policy = AutoLockPolicy.AFTER_1_MIN)
        rig.clock = 1_000L
        rig.host.stopped()
        assertEquals(1_000L, rig.route.backgroundedAt)
        assertEquals("presenceStopped:1000:true", rig.calls.last { it.startsWith("presence") })
        rig.clock = 60_999L
        rig.host.started(deviceSecure = true)
        assertTrue(rig.calls.none { it == "lockVault" })
        assertEquals(0L, rig.route.backgroundedAt)
        rig.host.stopped()
        rig.clock += 60_000L
        rig.host.started(deviceSecure = true)
        assertTrue("lockVault" in rig.calls)
        assertEquals(HostGate.LOCKED, rig.state.gate)
        assertEquals(0L, rig.route.backgroundedAt)
    }

    @Test
    fun `a vault that opens after the stop starts the clock then`() {
        // Power pressed during the unlock's decrypt: the stop saw the vault locked, the open lands after it.
        val rig = Rig(open = false, policy = AutoLockPolicy.AFTER_1_MIN)
        rig.clock = 1_000L
        rig.host.stopped()
        assertEquals(0L, rig.route.backgroundedAt)
        rig.clock = 2_000L
        rig.vault.value = true
        assertEquals(2_000L, rig.route.backgroundedAt)
        assertEquals("presenceStopped:2000:true", rig.calls.last { it.startsWith("presence") })
        rig.clock = 62_000L
        rig.host.started(deviceSecure = true)
        assertTrue("lockVault" in rig.calls)
    }

    @Test
    fun `a vault that opens in front starts no clock`() {
        val rig = Rig(open = false, policy = AutoLockPolicy.AFTER_1_MIN)
        rig.vault.value = true
        assertEquals(0L, rig.route.backgroundedAt)
        assertTrue(rig.calls.none { it.startsWith("presenceStopped") })
    }

    @Test
    fun `an unprovisioned device whose vault opens away starts no clock`() {
        val rig = Rig(wallets = 0, open = false, policy = AutoLockPolicy.AFTER_1_MIN)
        rig.host.stopped()
        rig.vault.value = true
        assertEquals(0L, rig.route.backgroundedAt)
        assertTrue(rig.calls.none { it == "presenceStopped:100000:true" })
    }

    @Test
    fun `leaving locked starts no clock`() {
        val rig = Rig(open = false)
        rig.host.stopped()
        assertEquals(0L, rig.route.backgroundedAt)
        assertEquals("presenceStopped:100000:false", rig.calls.last { it.startsWith("presence") })
    }

    @Test
    fun `a return before the stored policy loads keeps the clock for it`() {
        // A process-death restore: ON_START can precede the DataStore read.
        val rig = Rig(policy = null, route = HostRoute(backgroundedAt = 1_000L))
        rig.clock = 1_000L + 60_000L
        rig.host.started(deviceSecure = true)
        assertEquals(1_000L, rig.route.backgroundedAt)
        rig.autoLock.value = AutoLockPolicy.IMMEDIATELY
        assertTrue("lockVault" in rig.calls)
        assertTrue("autoLock:IMMEDIATELY" in rig.calls)
        assertEquals(0L, rig.route.backgroundedAt)
    }

    @Test
    fun `a policy that loads while the app is away waits for the return`() {
        val rig = Rig(policy = null)
        rig.clock = 1_000L
        rig.host.stopped()
        rig.clock = 1_000L + 120_000L
        rig.autoLock.value = AutoLockPolicy.AFTER_1_MIN
        assertTrue("nothing is evaluated while away", rig.calls.none { it == "lockVault" })
        assertEquals(1_000L, rig.route.backgroundedAt)
        rig.host.started(deviceSecure = true)
        assertTrue("lockVault" in rig.calls)
    }

    @Test
    fun `an unprovisioned device has nothing to lock`() {
        val rig = Rig(wallets = 0, policy = AutoLockPolicy.IMMEDIATELY, route = HostRoute(backgroundedAt = 1_000L))
        rig.host.started(deviceSecure = true)
        assertTrue(rig.calls.none { it == "lockVault" })
        assertEquals(0L, rig.route.backgroundedAt)
    }

    @Test
    fun `manual never locks on return`() {
        val rig = Rig(policy = AutoLockPolicy.MANUAL)
        rig.host.stopped()
        rig.clock += 24 * 3_600_000L
        rig.host.started(deviceSecure = true)
        assertTrue(rig.calls.none { it == "lockVault" })
        assertEquals(0L, rig.route.backgroundedAt)
    }

    @Test
    fun `the presence follows the activity`() {
        val rig = Rig()
        rig.host.stopped()
        rig.host.started(deviceSecure = true)
        val presence = rig.calls.filter { it.startsWith("presence") }
        assertEquals(listOf("presenceStopped:100000:true", "presenceStarted"), presence)
        assertTrue(rig.state.inputs.foreground)
    }

    // ---- the saved route -----------------------------------------------------------------------------------

    @Test
    fun `every field of the route survives the instance state`() {
        val route = HostRoute(
            root = RootScreen.BleSession,
            lastTab = WorkspaceTab.DEVICES,
            returnTo = RootScreen.Settings,
            popToRootSignal = 3,
            addressWalletId = "wi:1",
            pairingLinkOpen = true,
            scanLinkOpen = true,
            qrSessionLive = true,
            qrSignatureUnconfirmed = true,
            pairingNfcWaits = true,
            pairingWalletChoice = true,
            syncTarget = "aa",
            sessionAfterPairing = true,
            pairingAutoQr = true,
            pairingAutoBle = true,
            pairingAutoNfc = true,
            blePairUuid = "p",
            bleSessionUuid = "s",
            bleSessionPairUuid = "sp",
            pairingCard = "cc",
            backgroundedAt = 42L,
            stallNotice = StallNotice.CARD_UNANSWERED,
            syncAfterGrant = true,
            keptEnding = KeptEnding.UNPAIRED,
        )
        assertEquals(route, hostRouteOf(route.saved()))
        assertEquals(HostRoute(), hostRouteOf(HostRoute().saved()))
        // One distinct value per field, so a field the encoding forgot or swapped reads back as something else.
        val fields = HostRoute::class.java.declaredFields.count { !java.lang.reflect.Modifier.isStatic(it.modifiers) }
        assertEquals(fields, route.saved().size)
    }

    @Test
    fun `each flag of the route survives the instance state on its own`() {
        // Two flags set together cannot tell a swapped key from a right one: each is set alone here.
        val alone = listOf(
            HostRoute(pairingLinkOpen = true),
            HostRoute(scanLinkOpen = true),
            HostRoute(qrSessionLive = true),
            HostRoute(qrSignatureUnconfirmed = true),
            HostRoute(pairingNfcWaits = true),
            HostRoute(pairingWalletChoice = true),
            HostRoute(sessionAfterPairing = true),
            HostRoute(pairingAutoQr = true),
            HostRoute(pairingAutoBle = true),
            HostRoute(pairingAutoNfc = true),
            HostRoute(syncAfterGrant = true),
        )
        for (route in alone) assertEquals(route, hostRouteOf(route.saved()))
        val flags = HostRoute::class.java.declaredFields.count {
            !java.lang.reflect.Modifier.isStatic(it.modifiers) && it.type == java.lang.Boolean.TYPE
        }
        assertEquals(flags, alone.size)
    }

    @Test
    fun `a missing or unreadable field reads as its default`() {
        assertEquals(HostRoute(), hostRouteOf(emptyMap()))
        assertEquals(HostRoute(), hostRouteOf(mapOf("root" to "Gone", "lastTab" to 3, "backgroundedAt" to "x")))
    }
    @Test
    fun `the drawer marks the destination shown, and none on a screen no entry opens`() {
        val rig = Rig()
        assertNull("the Wallets tab is no drawer entry", rig.state.currentDestination)
        for (destination in HomeDestination.entries) {
            rig.host.openMenu(destination)
            assertEquals(destination, rig.state.currentDestination)
            rig.host.backToWorkspace()
        }
        rig.host.openAbout()
        assertNull("About is not a destination", rig.state.currentDestination)
    }

    @Test
    fun `the entry of the screen shown changes nothing, so it never returns to itself`() {
        val rig = Rig()
        rig.host.selectTab(WorkspaceTab.SCAN)
        rig.host.openMenu(HomeDestination.Settings)
        val before = rig.route
        rig.host.openMenu(HomeDestination.Settings)
        assertEquals(before, rig.route)
        assertEquals(RootScreen.ScanDesktop, rig.route.returnTo)
        rig.host.backToWorkspace()
        assertEquals(RootScreen.ScanDesktop, rig.route.root)
    }

    @Test
    fun `About opens from the drawer, lights no tab, returns where it was opened from, and is kept across a lock`() {
        val rig = Rig()
        rig.host.selectTab(WorkspaceTab.DEVICES)
        rig.host.openAbout()
        assertEquals(RootScreen.About, rig.route.root)
        assertEquals(RootScreen.Pairing, rig.route.returnTo)
        assertNull("About belongs to no tab", rig.state.selectedTab)
        rig.host.openAbout()
        assertEquals("a second pick keeps where it returns to", RootScreen.Pairing, rig.route.returnTo)
        rig.host.backToWorkspace()
        assertEquals(RootScreen.Pairing, rig.route.root)
        rig.host.openMenu(HomeDestination.Journal)
        rig.host.openAbout()
        assertEquals(RootScreen.Journal, rig.route.returnTo)
        rig.host.lockNow()
        assertEquals(RootScreen.About, rig.route.root)
        rig.vault.value = true
        assertEquals(RootScreen.About, rig.route.root)
    }

    @Test
    fun `the drawer's Lock closes the vault once and the gate locks`() {
        val rig = Rig()
        rig.host.lockNow()
        assertEquals(listOf("lockVault"), rig.calls.filter { it == "lockVault" })
        assertEquals(HostGate.LOCKED, rig.state.gate)
    }

    @Test
    fun `a scanned contact opens the address book, held for its screen, and back returns to the scan tab`() {
        val rig = Rig()
        rig.host.selectTab(WorkspaceTab.SCAN)
        val contact = ScannedContact("0x52908400098527886E0F7030069857D2E4169EE7", "Alice")
        rig.host.openScannedContact(contact)
        assertEquals(RootScreen.Contacts, rig.route.root)
        assertEquals(RootScreen.ScanDesktop, rig.route.returnTo)
        assertNull("the address book belongs to no tab", rig.host.state.value.selectedTab)
        assertEquals(HomeDestination.Contacts, rig.host.state.value.currentDestination)
        assertSame(contact, rig.host.scannedContact.take())
        assertNull("taken once", rig.host.scannedContact.take())
        rig.host.backToWorkspace()
        assertEquals(RootScreen.ScanDesktop, rig.route.root)
    }

    @Test
    fun `a lock drops a scanned contact no screen has taken, on either edge of the vault`() {
        val rig = Rig()
        rig.host.openScannedContact(ScannedContact("0x52908400098527886E0F7030069857D2E4169EE7"))
        rig.host.lockNow()
        assertNull(rig.host.scannedContact.take())
        rig.host.scannedContact.put(ScannedContact("0x52908400098527886E0F7030069857D2E4169EE7"))
        rig.vault.value = true
        assertNull(rig.host.scannedContact.take())
        assertEquals("the address book is kept across a lock", RootScreen.Contacts, rig.route.root)
    }
}
