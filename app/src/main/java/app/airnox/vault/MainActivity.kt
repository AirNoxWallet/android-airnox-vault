package app.airnox.vault

import android.app.KeyguardManager
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.snapshotFlow
import androidx.core.os.bundleOf
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.lifecycleScope
import app.airnox.vault.crypto.AddressMetaEnvelope
import app.airnox.vault.crypto.ContactBookEnvelope
import app.airnox.vault.crypto.DiskSapStaticRepository
import app.airnox.vault.crypto.KdfCalibration
import app.airnox.vault.crypto.SapStaticEnvelope
import app.airnox.vault.crypto.UnlockAttemptsEnvelope
import app.airnox.vault.crypto.WalletRecordEnvelope
import app.airnox.vault.data.AutoLockPolicy
import app.airnox.vault.data.SettingsRepository
import app.airnox.vault.data.StorageEpoch
import app.airnox.vault.data.settingsRepository
import app.airnox.vault.databinding.ActivityMainBinding
import app.airnox.vault.device.DeviceCoordinator
import app.airnox.vault.device.DeviceCoordinatorHolder
import app.airnox.vault.device.NfcResponderHolder
import app.airnox.vault.device.StaticHex
import app.airnox.vault.diag.Log
import app.airnox.vault.transport.DiskSapPeerStoreRepository
import app.airnox.vault.transport.HostCardUri
import app.airnox.vault.transport.NfcApduGate
import app.airnox.vault.transport.SapPeerStoreEnvelope
import app.airnox.vault.transport.SapSession
import app.airnox.vault.ui.address.AddressMetaStores
import app.airnox.vault.ui.address.HomeDestination
import app.airnox.vault.ui.components.ScreenSheet
import app.airnox.vault.ui.notify.AttentionCues
import app.airnox.vault.ui.pairing.PairingTransport
import app.airnox.vault.ui.pairing.PermissionOnResume
import app.airnox.vault.ui.pairing.hasBluetoothPermissions
import app.airnox.vault.ui.session.BleScheduledResponderFlow
import app.airnox.vault.ui.shell.AppPresence
import app.airnox.vault.ui.shell.AwayLockAlarm
import app.airnox.vault.ui.shell.NavDrawerHost
import app.airnox.vault.ui.shell.WorkspaceTab
import app.airnox.vault.ui.theme.AirNoxVaultTheme
import app.airnox.vault.ui.theme.ThemeMode
import app.airnox.vault.ui.theme.ThemeModeHolder
import app.airnox.vault.wallet.ContactStores
import app.airnox.vault.wallet.DiskAddressMetaRepository
import app.airnox.vault.wallet.DiskContactBookRepository
import app.airnox.vault.wallet.FileWalletVault
import app.airnox.vault.wallet.SealedAttemptLedgerStore
import app.airnox.vault.wallet.SystemThrottleClock
import app.airnox.vault.wallet.UnlockThrottle
import app.airnox.vault.wallet.VaultSession
import app.airnox.vault.wallet.WalletSession
import app.airnox.vault.wallet.WalletStore
import app.airnox.vault.wallet.dismissPromptLeftByRecreation
import app.airnox.vault.journal.ActionJournals
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/** Whether a root screen opens a link of its own, so the card-free responder stands down under it. An exhaustive
 * `when`: a new screen must not compile into "owns nothing", which would arm a second radio. */
private fun ownsTheLink(root: RootScreen): Boolean = when (root) {
    RootScreen.Session, RootScreen.BleSession -> true
    // `BleScheduled` is deliberately false: that destination IS this responder, made visible.
    RootScreen.BleScheduled -> false
    // Reported per step by their own flows; see the note above.
    RootScreen.Pairing, RootScreen.ScanDesktop -> false
    RootScreen.Addresses, RootScreen.Wallets, RootScreen.AddWallet, RootScreen.Settings, RootScreen.Journal,
    RootScreen.About, RootScreen.Contacts,
    -> false
}

/** Whether SOMETHING ELSE holds the device's single link, so the card-free responder must stand down
 * ([app.airnox.vault.ui.session.ResponderArming.armed]). */
internal fun anotherLinkIsOpen(
    root: RootScreen,
    pairingLinkOpen: Boolean,
    scanLinkOpen: Boolean,
    nfcPairingWaits: Boolean = false,
): Boolean = ownsTheLink(root) ||
    (root == RootScreen.Pairing && (pairingLinkOpen || nfcPairingWaits)) ||
    (root == RootScreen.ScanDesktop && scanLinkOpen)

/** The scanned card as saveable text: the hex of its static, then of its token (no route reads its transports again). */
internal fun savedCard(card: HostCardUri.HostCard?): String? = card?.let { StaticHex.encode(it.staticPub + it.token) }

/** The card [savedCard] wrote; null for none, or for text that is not one. */
internal fun cardOfSaved(text: String?): HostCardUri.HostCard? {
    val bytes = text?.let { StaticHex.decode(it) } ?: return null
    if (bytes.size != HostCardUri.STATIC_SIZE + HostCardUri.TOKEN_SIZE) return null
    val static = bytes.copyOfRange(0, HostCardUri.STATIC_SIZE)
    return HostCardUri.HostCard(static, bytes.copyOfRange(HostCardUri.STATIC_SIZE, bytes.size), emptyList())
}

internal enum class RootScreen {
    Addresses, Pairing, Wallets, AddWallet, Session, BleSession, BleScheduled, Settings, ScanDesktop, Journal, About,
    Contacts,
}

/** Which root screen a bottom-bar tab opens. */
internal fun rootFor(tab: WorkspaceTab): RootScreen = when (tab) {
    WorkspaceTab.WALLETS -> RootScreen.Wallets
    WorkspaceTab.SCAN -> RootScreen.ScanDesktop
    WorkspaceTab.DEVICES -> RootScreen.Pairing
}

/** Where "Share and sync" goes once a pairing's grant is written, by the transport the pairing used. */
internal fun rootAfterGrant(transport: PairingTransport): RootScreen = when (transport) {
    PairingTransport.BLE -> RootScreen.BleScheduled
    else -> RootScreen.Session
}

/** Where the workspace stands once the app is unlocked again, given where it was when it locked. A session screen
 * owns a link the lock has already closed, so coming back to it would re-open a camera or re-air a card shape
 * nobody listens for: those return to the last tab. */
internal fun rootAfterUnlock(root: RootScreen, lastTab: WorkspaceTab): RootScreen = when (root) {
    RootScreen.Session, RootScreen.BleSession -> rootFor(lastTab)
    else -> root
}

/** What a bottom-bar tap MEANS, given where the user already is. */
internal sealed interface TabTap {
    /** A different section: go there. */
    data class Navigate(val to: RootScreen) : TabTap

    /** The section the user is already in: take them to the top of it. */
    data object PopToRoot : TabTap
}

internal fun tabTapFor(tab: WorkspaceTab, root: RootScreen): TabTap =
    if (rootFor(tab) == root) TabTap.PopToRoot else TabTap.Navigate(rootFor(tab))

/** Which tab a root screen belongs under, or null for one that belongs to none. */
internal fun tabFor(root: RootScreen): WorkspaceTab? = when (root) {
    RootScreen.Wallets, RootScreen.Addresses -> WorkspaceTab.WALLETS
    RootScreen.ScanDesktop -> WorkspaceTab.SCAN
    RootScreen.Pairing -> WorkspaceTab.DEVICES
    RootScreen.AddWallet, RootScreen.Session, RootScreen.BleSession, RootScreen.BleScheduled,
    RootScreen.Settings, RootScreen.Journal, RootScreen.About, RootScreen.Contacts,
    -> null
}

/** The tab the bottom bar lights on [root]: its own ([tabFor]), the [lastTab] while a wallet is being added, and
 * none on a screen about the whole app. An exhaustive `when`, so a new screen has to decide. */
internal fun litTabFor(root: RootScreen, lastTab: WorkspaceTab): WorkspaceTab? = when (root) {
    RootScreen.Wallets, RootScreen.Addresses, RootScreen.ScanDesktop, RootScreen.Pairing -> tabFor(root)
    RootScreen.AddWallet -> lastTab
    RootScreen.Settings, RootScreen.Journal, RootScreen.About, RootScreen.Contacts, RootScreen.BleScheduled,
    RootScreen.Session, RootScreen.BleSession,
    -> null
}

/** Which root screen a navigation drawer destination opens. */
internal fun rootFor(destination: HomeDestination): RootScreen = when (destination) {
    HomeDestination.Addresses -> RootScreen.Addresses
    HomeDestination.Contacts -> RootScreen.Contacts
    // The card-free responder has a menu entry, because it derives its own rendezvous. The card-routed ones do not:
    // without a card they have nothing to advertise.
    HomeDestination.WaitForDesktop -> RootScreen.BleScheduled
    HomeDestination.Journal -> RootScreen.Journal
    HomeDestination.Settings -> RootScreen.Settings
}



/** The asset with the verified tokens, copied from `data/tokens.json` by the build. */
internal const val TRUSTED_TOKENS_ASSET = "tokens.json"
private const val TRUSTED_TOKENS_TAG = "TrustedTokens"

/** Where the host's route is kept in the instance state. */
private const val HOST_ROUTE = "host.route"

/** [HostEffects] over the process-scoped holders. */
private object AppHostEffects : HostEffects {
    override fun appPassword(): CharArray? = VaultSession.appPassword

    override fun coordinatorReady(): Boolean = DeviceCoordinatorHolder.isReady()

    override suspend fun bootstrapCoordinator(password: CharArray) {
        DeviceCoordinatorHolder.bootstrap(password)
    }

    override fun journalReady(): Boolean = ActionJournals.journal?.keyHeld ?: true

    override suspend fun openJournal(password: CharArray) {
        ActionJournals.journal?.let { journal -> withContext(Dispatchers.IO) { journal.openKey(password) } }
    }

    // The link, the coordinator, the journal's key: one teardown with the held-request lock, each step contained. The
    // host's runs every step: it follows the vault's close, and its collector joins it before the next open's
    // bootstrap.
    override suspend fun closeForLock() = AppPresence.closeForLock(live = { true })

    // The native wallet sessions close in lockstep, so a relocked app holds no plaintext seed in memory.
    override fun lockVault() {
        VaultSession.close()
        WalletSession.closeAll()
    }

    override fun presenceStarted() = AppPresence.onStart()

    override fun presenceStopped(nowMs: Long, vaultOpen: Boolean) = AppPresence.onStop(nowMs, vaultOpen)

    override fun presenceAutoLock(policy: AutoLockPolicy) {
        AppPresence.autoLock = policy
    }

    override suspend fun armNfc() {
        NfcResponderHolder.arm()
    }

    override fun disarmNfc(readiness: NfcApduGate.Readiness) {
        NfcResponderHolder.disarm(readiness)
    }
}


private const val THEME_TAG = "AirNoxTheme"

/** The stored theme, read at once; a store that cannot be read is AUTO, as a first launch is. Blocking. */
private fun storedThemeMode(context: Context): ThemeMode {
    val started = SystemClock.elapsedRealtime()
    val mode = runCatching { runBlocking { settingsRepository(context).themeMode.first() } }
        .onFailure { Log.w(THEME_TAG, "stored theme unreadable: ${it.javaClass.simpleName}") }
        .getOrDefault(ThemeMode.AUTO)
    Log.i(THEME_TAG, "stored theme read in ${SystemClock.elapsedRealtime() - started} ms")
    return mode
}

/** The app host: binds the durable stores at startup and renders [HostController]. */
class MainActivity : AppCompatActivity() {
    // The boot unlock's failed-attempt counter, sealed under filesDir/lock (see UnlockThrottle for the rule).
    internal val unlockThrottle by lazy {
        UnlockThrottle(
            SealedAttemptLedgerStore(File(applicationContext.filesDir, "lock"), UnlockAttemptsEnvelope) {
                applicationContext.getSystemService(KeyguardManager::class.java)?.isDeviceLocked == true
            },
            SystemThrottleClock(applicationContext.contentResolver),
        )
    }

    internal val settings: SettingsRepository by lazy { settingsRepository(applicationContext) }

    internal lateinit var host: HostController
        private set

    private lateinit var binding: ActivityMainBinding

    private lateinit var drawer: NavDrawerHost

    private companion object {
        /** Host instances between their onCreate and onDestroy; main thread only. */
        var liveHosts = 0
    }

    // The stored theme before this activity's resources are built, so its first frame is already in it.
    override fun attachBaseContext(newBase: Context) {
        ThemeModeHolder.app.load { storedThemeMode(newBase.applicationContext) }
        super.attachBaseContext(newBase)
    }

    /** The card's arming follows this host's scope, which a stop and a destroy in one message never reach: the
     * last host to go disarms it here (a newer host already started keeps its own arming). */
    override fun onDestroy() {
        liveHosts--
        if (liveHosts == 0) NfcResponderHolder.hostGone(changingConfigurations = isChangingConfigurations)
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBundle(HOST_ROUTE, bundleOf(*host.route.saved().toList().toTypedArray()))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        liveHosts++
        AttentionCues.install(this)
        AppPresence.alarm = AwayLockAlarm(applicationContext)
        installSplashScreen()
        // Before the restore, which rebuilds the screens: an XML screen takes its seams through its constructor.
        supportFragmentManager.fragmentFactory = HostFragmentFactory(this)
        super.onCreate(savedInstanceState)
        // Before the window is first shown, and for its life: no other app's overlay sits over a decision here.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) window.setHideOverlayWindows(true)
        // A device prompt restored with this host belongs to a caller the old host took with it: close it, so the
        // person is back on the lock screen and can ask again.
        if (savedInstanceState != null) dismissPromptLeftByRecreation(this)
        enableEdgeToEdge()
        // The storage epoch first: a store in a format this build does not read is wiped before any store binds
        // to it. One that could not be read or wiped stops the app, as a new wallet put in it would go at the next
        // start.
        check(
            StorageEpoch.ensureThenJournal(applicationContext.filesDir) {
                // the journal's size, read on its own thread at each unlock; over the application, never this activity
                val app = applicationContext
                ActionJournals.attach(it) { runBlocking { settingsRepository(app).storedJournalCapacity() } }
                ActionJournals.journal
            },
        ) { "storage epoch: the old store could not be read or wiped" }
        // Bind the durable wallet vault before the first composition, so the provisioning gate reflects
        // the persisted registry from frame one (an already-provisioned device never flashes onboarding).
        val vaultDir = File(applicationContext.filesDir, "vault")
        WalletStore.attach(FileWalletVault(vaultDir, WalletRecordEnvelope(vaultDir)))
        // WHAT THE DEVICE REMEMBERS ABOUT ITS ADDRESSES — the labels, the hidden flags and the recorded set — one
        // sealed document per wallet under filesDir/meta.
        AddressMetaStores.attach(
            DiskAddressMetaRepository(applicationContext.filesDir, AddressMetaEnvelope(applicationContext.filesDir)),
        )
        // Each wallet's CONTACT BOOK, one sealed document per wallet under filesDir/contacts, attached beside it.
        ContactStores.attach(
            DiskContactBookRepository(applicationContext.filesDir, ContactBookEnvelope(applicationContext.filesDir)),
        )
        // The AirGap device coordinator: owns the sealed SAP identity + paired-desktop roster, bootstrapped at unlock
        // (below). Attached here so a real device has its identity DURABLE from the first unlock; a device without
        // secure hardware leaves it un-activated (the coordinator never throws).
        val sapDir = File(applicationContext.filesDir, "sap")
        DeviceCoordinatorHolder.attach(
            DeviceCoordinator(
                DiskSapStaticRepository(sapDir, SapStaticEnvelope(sapDir)) {
                    KdfCalibration.forThisDevice()
                },
                DiskSapPeerStoreRepository(sapDir, SapPeerStoreEnvelope(sapDir)),
            ),
        )
        // Installs the verified-token list before any session can open. A failure is logged and survived on purpose:
        // the list only softens a finding, so without it every contract reads as unverified and the checks are
        // stricter.
        runCatching {
            applicationContext.assets.open(TRUSTED_TOKENS_ASSET).use { it.readBytes() }
        }.mapCatching { SapSession.installTrustedTokens(it) }
            .onSuccess { Log.i(TRUSTED_TOKENS_TAG, "trusted-token dictionary installed: $it entries") }
            .onFailure {
                Log.e(TRUSTED_TOKENS_TAG, "no trusted-token dictionary — signing screens against nothing", it)
            }

        // The SWKS-M hardware key is setUnlockedDeviceRequired, which Android only allows once a secure screen lock
        // exists; the host gates an unprovisioned device without one, re-read on every start (it may have been set
        // in Settings while away).
        val keyguard = getSystemService(KeyguardManager::class.java)
        host = HostController(
            scope = lifecycleScope,
            effects = AppHostEffects,
            route = savedInstanceState?.getBundle(HOST_ROUTE)?.let { saved ->
                @Suppress("DEPRECATION") // the typed getters need each key's type; the route reads its own
                hostRouteOf(saved.keySet().associateWith { saved.get(it) })
            } ?: HostRoute(),
            deviceSecure = keyguard?.isDeviceSecure == true,
            vaultOpen = VaultSession.opened,
            wallets = WalletStore.walletsState,
            autoLock = settings.autoLock,
            rosterVersion = DeviceCoordinatorHolder.rosterVersionState,
            identity = DeviceCoordinatorHolder.identityState,
            now = SystemClock::elapsedRealtime,
        )
        lifecycle.addObserver(
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_START -> host.started(deviceSecure = keyguard?.isDeviceSecure == true)
                    Lifecycle.Event.ON_STOP -> host.stopped()
                    else -> Unit
                }
            },
        )
        // ...and the Bluetooth permission the arming reads, on every resume: the grant the app asks for itself
        // crosses no foreground boundary.
        lifecycle.addObserver(PermissionOnResume({ hasBluetoothPermissions() }, host::bluetoothPermission))
        host.start()

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        drawer = NavDrawerHost(binding.hostDrawer, binding.navDrawer, this, onBackPressedDispatcher)
        // Below Android 11 a child that consumes the insets keeps them from its siblings: the drawer gets them first.
        ViewCompat.setOnApplyWindowInsetsListener(binding.hostDrawer) { view, insets ->
            ViewCompat.dispatchApplyWindowInsets(binding.navDrawer, insets)
            ViewCompat.onApplyWindowInsets(view, insets)
        }
        // A pick of another screen snaps the drawer shut as show() builds that screen; the slide runs only for a pick
        // of the screen already shown, which changes no route.
        binding.navDrawer.onDestination = { destination ->
            drawer.close()
            host.openMenu(destination)
        }
        binding.navDrawer.onAbout = {
            drawer.close()
            host.openAbout()
        }
        // Closed in this frame, before the vault closes and the lock's screen is built: nothing of the drawer shows on
        // or behind the lock. show() closes it too, for every other way a lock lands.
        binding.navDrawer.onLock = {
            drawer.closeNow()
            host.lockNow()
        }
        lifecycleScope.launch {
            host.state.map { it.currentDestination to (it.route.root == RootScreen.About) }.distinctUntilChanged()
                .collect { (destination, about) -> binding.navDrawer.mark(destination, about) }
        }

        // OPEN THE APP AND BE DISCOVERABLE: the card-free responder is composed here, over the host's screen, so a
        // paired desktop's Sync or Send finds this phone without the user walking to "Wait for desktop".
        binding.hostResponder.setContent {
            val mode by ThemeModeHolder.app.mode.collectAsState()
            val state by host.state.collectAsState()
            AirNoxVaultTheme(themeMode = mode) {
                if (state.responderRuns) {
                    BleScheduledResponderFlow(
                        onExit = host::backToWorkspace,
                        visible = state.shown,
                        onDeviceIsAsking = host::deviceIsAsking,
                        syncAfterGrant = state.route.syncAfterGrant,
                        onSyncStarted = host::syncStarted,
                        onSyncNotStarted = host::syncNotStarted,
                        keptEnding = state.route.keptEnding?.message,
                        onEnded = host::responderEnded,
                        onOpened = host::responderOpened,
                    )
                }
            }
        }

        // The screen for every change of the host or of what an NFC session holds, the first one before onCreate returns
        // (the main dispatcher is immediate), so no restored screen's view is built under a gate that has since closed.
        // A restored fragment for the same screen is kept, which is how a recreation comes back to it.
        lifecycleScope.launch {
            combine(host.state, snapshotFlow { nfcHeldOf(NfcResponderHolder.held) }, ::hostScreenOf)
                .distinctUntilChanged()
                .collect(::show)
        }
        // A sheet opened over one screen ends when the responder comes over it or leaves it: one opened from the
        // responder has the activity's lifecycle, so no view's end takes it away.
        lifecycleScope.launch {
            host.state.map { it.shown }.distinctUntilChanged().collect { shown ->
                ScreenSheet.end()
                if (shown) drawer.closeNow()
                binding.hostResponder.isVisible = shown
            }
        }
        // A later change of the stored theme: a different night mode recreates this activity, and the BLE responder
        // is kept across it.
        lifecycleScope.launch { settings.themeMode.collect(ThemeModeHolder.app::apply) }
    }

    /** Show [screen] in the host's container: the screen there is kept when it is the same, else its view ends
     * before the next screen's is built, as a composition left before the next was composed. */
    private fun show(screen: HostScreen) {
        val fragments = supportFragmentManager
        val current = fragments.findFragmentById(R.id.host_screen)
        // Another screen closes the drawer at once, whatever moved the route: only a pick or the user's own way off
        // a screen does it while the drawer is open, and a route that moves by itself must not slide under it.
        if (current?.tag != screen.tag || !drawerStaysOpenOver(screen, host.state.value.shown)) drawer.closeNow()
        if (current != null && current.tag == screen.tag) return
        // A sheet over the old screen goes with it, the responder's own included (a held request coming forward).
        ScreenSheet.end()
        if (current != null) fragments.beginTransaction().remove(current).commitNowAllowingStateLoss()
        val next = fragments.fragmentFactory.instantiate(classLoader, fragmentClassOf(screen).name)
        next.arguments = bundleOf(HostScreenFragment.ARG_SCREEN to screen.tag)
        fragments.beginTransaction().add(R.id.host_screen, next, screen.tag).commitNowAllowingStateLoss()
    }

    /** Opens the navigation drawer from [from], a workspace screen's burger, which gets the focus back when it
     * closes. Never over a screen the drawer may not stay open over ([drawerStaysOpenOver]). */
    internal fun openDrawer(from: View) {
        val shown = supportFragmentManager.findFragmentById(R.id.host_screen)?.tag?.let(::hostScreenOfTag) ?: return
        if (drawerStaysOpenOver(shown, host.state.value.shown)) drawer.open(from)
    }
}
