package app.airnox.vault

import android.content.Intent
import android.provider.Settings
import androidx.annotation.VisibleForTesting
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.runtime.snapshotFlow
import androidx.core.os.LocaleListCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentFactory
import app.airnox.vault.data.AutoLockPolicy
import app.airnox.vault.device.DeviceCoordinatorHolder
import app.airnox.vault.device.LockedWalletAsks
import app.airnox.vault.diag.Log
import app.airnox.vault.journal.ActionJournal
import app.airnox.vault.journal.ActionJournals
import app.airnox.vault.journal.JournalEntry
import app.airnox.vault.journal.JournalKeyUnavailableException
import app.airnox.vault.journal.JournalResize
import app.airnox.vault.text.CarriedLocales
import app.airnox.vault.transport.QrBacking
import app.airnox.vault.ui.about.AboutFragment
import app.airnox.vault.ui.about.AboutSeams
import app.airnox.vault.ui.address.AddressFragment
import app.airnox.vault.ui.address.AddressSeams
import app.airnox.vault.ui.address.SessionWalletCatalog
import app.airnox.vault.ui.address.WalletCatalog
import app.airnox.vault.ui.components.QrBackingState
import app.airnox.vault.ui.contacts.ContactWallet
import app.airnox.vault.ui.contacts.ContactsFragment
import app.airnox.vault.ui.contacts.ContactsSeams
import app.airnox.vault.ui.journal.DeletedWalletProbe
import app.airnox.vault.ui.journal.JournalFragment
import app.airnox.vault.ui.journal.JournalRead
import app.airnox.vault.ui.journal.JournalSeams
import app.airnox.vault.ui.journal.JournalWallet
import app.airnox.vault.ui.journal.rosterNames
import app.airnox.vault.ui.lock.DeviceLockRequiredFragment
import app.airnox.vault.ui.lock.DeviceLockRequiredSeams
import app.airnox.vault.ui.lock.LockFragment
import app.airnox.vault.ui.lock.LockSeams
import app.airnox.vault.ui.lock.UnlockOutcome
import app.airnox.vault.ui.onboarding.AddWalletFragment
import app.airnox.vault.ui.onboarding.CommitDevice
import app.airnox.vault.ui.onboarding.FirstRunFragment
import app.airnox.vault.ui.onboarding.NativeCommitDevice
import app.airnox.vault.ui.onboarding.NativeSeedVault
import app.airnox.vault.ui.onboarding.OnboardingSeams
import app.airnox.vault.ui.onboarding.SeedVault
import app.airnox.vault.ui.settings.SettingsFragment
import app.airnox.vault.ui.settings.SettingsSeams
import app.airnox.vault.ui.shell.DeviceStatus
import app.airnox.vault.ui.shell.DeviceStatusHolder
import app.airnox.vault.ui.shell.ShellChrome
import app.airnox.vault.ui.shell.WorkspaceSeams
import app.airnox.vault.ui.shell.WorkspaceTab
import app.airnox.vault.ui.shell.deviceStatusFlow
import app.airnox.vault.ui.theme.ThemeMode
import app.airnox.vault.ui.theme.ThemeModeHolder
import app.airnox.vault.ui.wallets.DeviceWalletDirectory
import app.airnox.vault.ui.wallets.WalletDirectory
import app.airnox.vault.ui.wallets.OpenWalletQuestion
import app.airnox.vault.ui.wallets.WalletsFragment
import app.airnox.vault.ui.wallets.WalletsSeams
import app.airnox.vault.wallet.ContactFamilies
import app.airnox.vault.wallet.ContactStore
import app.airnox.vault.wallet.ContactStores
import app.airnox.vault.wallet.DeviceContactFamilies
import app.airnox.vault.wallet.NoContacts
import app.airnox.vault.wallet.NativeContactBook
import app.airnox.vault.wallet.ScannedContact
import app.airnox.vault.wallet.VaultSession
import app.airnox.vault.wallet.WalletSession
import app.airnox.vault.wallet.WalletStore
import java.util.WeakHashMap
import java.util.concurrent.ExecutionException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/** The fragment class that shows [screen]: a screen moved to XML has its own, every other one is a
 * [HostScreenFragment] composing its flow. */
internal fun fragmentClassOf(screen: HostScreen): Class<out Fragment> = when (screen) {
    HostScreen.Root(RootScreen.Settings) -> SettingsFragment::class.java
    HostScreen.Root(RootScreen.Journal) -> JournalFragment::class.java
    HostScreen.Root(RootScreen.Wallets) -> WalletsFragment::class.java
    HostScreen.Root(RootScreen.Addresses) -> AddressFragment::class.java
    HostScreen.Root(RootScreen.About) -> AboutFragment::class.java
    HostScreen.Root(RootScreen.AddWallet) -> AddWalletFragment::class.java
    HostScreen.Root(RootScreen.Contacts) -> ContactsFragment::class.java
    HostScreen.Gate(HostGate.ONBOARDING) -> FirstRunFragment::class.java
    HostScreen.Gate(HostGate.LOCKED) -> LockFragment::class.java
    HostScreen.Gate(HostGate.DEVICE_LOCK_REQUIRED) -> DeviceLockRequiredFragment::class.java
    else -> HostScreenFragment::class.java
}

/** Builds the host's screens, a restored one included, with what each needs from [main]: an XML screen takes its
 * seams through its constructor; any other class is built as the platform builds it. */
internal class HostFragmentFactory(private val main: MainActivity) : FragmentFactory() {
    override fun instantiate(classLoader: ClassLoader, className: String): Fragment =
        when (loadFragmentClass(classLoader, className)) {
            SettingsFragment::class.java -> SettingsFragment(HostSettingsSeams(main), HostWorkspaceSeams(main))
            JournalFragment::class.java -> JournalFragment(HostJournalSeams(main), HostWorkspaceSeams(main))
            WalletsFragment::class.java -> WalletsFragment(HostWalletsSeams(main), HostWorkspaceSeams(main))
            AddressFragment::class.java -> AddressFragment(HostAddressSeams(main), HostWorkspaceSeams(main))
            AboutFragment::class.java -> AboutFragment(HostAboutSeams(main), HostWorkspaceSeams(main))
            ContactsFragment::class.java -> ContactsFragment(HostContactsSeams(main), HostWorkspaceSeams(main))
            FirstRunFragment::class.java -> FirstRunFragment(HostOnboardingSeams(main, addMode = false))
            AddWalletFragment::class.java -> AddWalletFragment(HostOnboardingSeams(main, addMode = true))
            LockFragment::class.java -> LockFragment(HostLockSeams(main))
            DeviceLockRequiredFragment::class.java -> DeviceLockRequiredFragment(HostDeviceLockRequiredSeams(main))
            else -> super.instantiate(classLoader, className)
        }
}

/** The Settings screen's access to the host: the theme, the auto-lock, the stored settings, the language and the
 * journal's size. */
internal class HostSettingsSeams(private val main: MainActivity) : SettingsSeams {
    override val themeMode: Flow<ThemeMode> get() = ThemeModeHolder.app.mode
    override val autoLock: Flow<AutoLockPolicy>
        get() = main.host.state.map { it.inputs.autoLock ?: AutoLockPolicy.AFTER_1_MIN }.distinctUntilChanged()
    override val qrBacking: Flow<QrBacking> get() = QrBackingState.of(main.applicationContext)
    override val qrFrameMs: Flow<Long> get() = main.settings.qrFrameMs
    override suspend fun setThemeMode(mode: ThemeMode) = main.settings.setThemeMode(mode)
    override suspend fun setAutoLock(policy: AutoLockPolicy) = main.settings.setAutoLock(policy)
    override suspend fun setQrBacking(backing: QrBacking) = main.settings.setQrBacking(backing)
    override suspend fun setQrFrameMs(ms: Long) = main.settings.setQrFrameMs(ms)
    override val journalCapacity: Flow<Int> get() = main.settings.journalCapacity
    override suspend fun resizeJournal(entries: Int, atMost: Long?): JournalResize {
        val journal = ActionJournals.journal ?: return JournalResize.Done
        return withContext(Dispatchers.IO) { journal.resize(entries, atMost) }
    }
    override suspend fun setJournalCapacity(entries: Int) = main.settings.setJournalCapacity(entries)
    override val linkOpen: Flow<Boolean>
        get() = combine(DeviceStatusHolder.centralConnectedState, DeviceStatusHolder.pairingState) { central, pairing ->
            central || pairing
        }.distinctUntilChanged()
    override val carriedLanguages: List<String> get() = CarriedLocales.of(main)
    // The first of the app's languages: a list set from outside (`cmd locale set-app-locales`) may name several.
    override fun appLanguage(): String = AppCompatDelegate.getApplicationLocales()[0]?.toLanguageTag() ?: ""
    override fun setAppLanguage(tag: String) =
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(tag))
    override fun back() = main.host.backToWorkspace()
}

/** The About screen's seams over the host: its way back to the workspace. */
internal class HostAboutSeams(private val main: MainActivity) : AboutSeams {
    override fun back() = main.host.backToWorkspace()
}

// The deleted-wallet probe's last "none" per journal, kept for the process (main thread).
private val probes = WeakHashMap<ActionJournal, DeletedWalletProbe>()

/** The journal screen's access to the host. A missing key, a missing journal or a failed read is reported as such,
 * never thrown. */
private class HostJournalSeams(private val main: MainActivity) : JournalSeams {
    override var noDeletedWalletAt: DeletedWalletProbe?
        get() = ActionJournals.journal?.let { probes[it] }
        set(value) {
            ActionJournals.journal?.let { journal -> if (value == null) probes.remove(journal) else probes[journal] = value }
        }

    override suspend fun page(before: Long?, limit: Int, filter: (JournalEntry) -> Boolean): JournalRead {
        val journal = ActionJournals.journal ?: return JournalRead.Failed
        if (!journal.keyHeld) return JournalRead.KeyNotHeld
        return withContext(Dispatchers.IO) {
            try {
                JournalRead.Page(journal.page(before, limit, filter))
            } catch (e: ExecutionException) {
                if (e.cause is JournalKeyUnavailableException) JournalRead.KeyNotHeld else JournalRead.Failed
            } catch (e: Exception) {
                JournalRead.Failed
            }
        }
    }

    override fun wallets(): List<JournalWallet> = WalletStore.walletsState.value.map { JournalWallet(it.id, it.name) }

    override suspend fun peerNames(): Map<String, String> = try {
        rosterNames(DeviceCoordinatorHolder.pairedPeers())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        emptyMap()
    }

    override fun back() = main.host.backToWorkspace()
}

/** The Wallets screen's access to the host. A missing password, or any outcome but an open, leaves a wallet
 * locked. */
private class HostWalletsSeams(private val main: MainActivity) : WalletsSeams {
    override val directory: WalletDirectory = DeviceWalletDirectory()
    override val askedWhileLocked: Flow<Set<String>> get() = snapshotFlow { LockedWalletAsks.walletIds }
    override val popToRootSignal: Flow<Int>
        get() = main.host.state.map { it.route.popToRootSignal }.distinctUntilChanged()

    override suspend fun unlock(walletId: String): Boolean {
        val password = VaultSession.appPassword
        return password != null && openWalletSession(main, walletId, password) == UnlockOutcome.OPENED
    }

    override fun addWallet() = main.host.addWallet()
    override fun openWallet(walletId: String) = main.host.openWallet(walletId)
    override val openQuestion: OpenWalletQuestion get() = main.host.walletQuestion
}

/** The address screens' access to the host. A missing password, or any outcome but an open, leaves a wallet
 * locked. */
private class HostAddressSeams(private val main: MainActivity) : AddressSeams {
    override val catalog: WalletCatalog = SessionWalletCatalog()
    override val walletId: String? get() = main.host.state.value.route.addressWalletId
    override val changes: Flow<Unit>
        get() = combine(WalletStore.walletsState, snapshotFlow { WalletSession.openGeneration }) { _, _ -> }
    override val showHidden: Flow<Boolean> get() = main.settings.showHidden
    override suspend fun setShowHidden(shown: Boolean) = main.settings.setShowHidden(shown)
    override val qrBacking: Flow<QrBacking> get() = QrBackingState.of(main.applicationContext)

    override suspend fun unlock(walletId: String): Boolean {
        val password = VaultSession.appPassword
        return password != null && openWalletSession(main, walletId, password) == UnlockOutcome.OPENED
    }

    override fun back() = main.host.backToWorkspace()
}

/** The address book's access to the host: the wallets, each wallet's sealed book (none for a wallet the store no
 * longer holds, so a late write cannot put its book back), the contact the Scan tab read, and the way back. */
private class HostContactsSeams(private val main: MainActivity) : ContactsSeams {
    override val wallets: Flow<List<ContactWallet>>
        get() = WalletStore.walletsState.map { list -> list.map { ContactWallet(it.id, it.name) } }.distinctUntilChanged()
    override val preferredWalletId: String? get() = main.host.state.value.route.addressWalletId
    override val families: ContactFamilies get() = DeviceContactFamilies
    override val limits: NativeContactBook.Limits get() = NativeContactBook.limits

    override fun store(walletId: String): ContactStore =
        if (WalletStore.walletsState.value.any { it.id == walletId }) ContactStores.of(walletId) else NoContacts

    override fun takeScanned(): ScannedContact? = main.host.scannedContact.take()
    override fun scan() = main.host.selectTab(WorkspaceTab.SCAN)
    override fun back() = main.host.backToWorkspace()
}

/** The lock screen's access to the host: an attempt runs the password check and the device prompt off the main
 * thread. When the throttle cannot be read, the attempt itself refuses. */
private class HostLockSeams(private val main: MainActivity) : LockSeams {
    override suspend fun unlock(password: CharArray): UnlockOutcome = attemptUnlock(
        password,
        open = { openVault(main, password, main.unlockThrottle) },
        keep = { VaultSession.open(it) }, // the gate follows
        closeSeeds = { WalletSession.closeAll() },
    )

    override suspend fun waitMs(): Long =
        withContext(Dispatchers.Default) { runCatching { main.unlockThrottle.remainingMs() }.getOrDefault(0L) }
}

/** Onboarding's seams over the host. A first run ([addMode] off) holds the host's gate from the commit's start
 * until it says how the commit ended, so the commit's own store does not flip the gate under it; once stored it
 * keeps the screen until its last step is left or the vault locks, and "Pair a desktop" lands on the Devices tab. */
internal class HostOnboardingSeams(
    private val main: MainActivity,
    override val addMode: Boolean,
) : OnboardingSeams {
    override val vault: SeedVault = NativeSeedVault()
    override val device: CommitDevice get() = commitDevice ?: NativeCommitDevice(main)
    override val heldNames: List<String>
        get() = if (addMode) WalletStore.walletsState.value.map { it.name } else emptyList()

    override fun commitStarted() {
        if (!addMode) main.host.onboardingCommitStarted()
    }

    override fun stored() = main.host.onboardingStored()

    override fun finished() = land(WorkspaceTab.WALLETS)

    override fun pairDesktop() = land(WorkspaceTab.DEVICES)

    private fun land(tab: WorkspaceTab) =
        if (addMode) main.host.showWallets() else main.host.onboardingEnded(tab)

    override fun commitEnded() {
        if (!addMode) main.host.onboardingEnded(null)
    }

    override fun cancelAdd() = main.host.showWallets()

    companion object {
        /** The commit's device steps in both modes; null takes the phone's own. */
        @VisibleForTesting
        @Volatile
        var commitDevice: CommitDevice? = null
    }
}

/** The device-lock gate's seams over the host: the system's security settings, if this device has them. */
private class HostDeviceLockRequiredSeams(private val main: MainActivity) : DeviceLockRequiredSeams {
    override fun openSecuritySettings() {
        // Near-universal intent; guard the rare stripped-OEM case rather than crash.
        runCatching { main.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS)) }
            .onFailure { Log.w("SwksVault", "no security settings activity: ${it.javaClass.simpleName}") }
    }
}

/** The workspace frame's seams over the host: the chrome from the host's state (a tab goes to the host, the burger
 * opens its drawer), the device's status, and the wallets the last sync could not send that are still locked, read
 * from the holders' snapshot state. */
private class HostWorkspaceSeams(private val main: MainActivity) : WorkspaceSeams {
    override val chrome: Flow<ShellChrome?>
        get() = main.host.state.map { it.selectedTab }.distinctUntilChanged()
            .map { tab -> ShellChrome(tab, main.host::selectTab, main::openDrawer) }

    override val deviceStatus: Flow<DeviceStatus> get() = deviceStatusFlow(main)

    override val lockedWallets: Flow<List<String>>
        get() = snapshotFlow {
            if (LockedWalletAsks.walletIds.isEmpty()) {
                emptyList()
            } else {
                WalletSession.openGeneration // isOpen asks native: this read is what moves the list when one opens
                LockedWalletAsks.stillLocked(WalletStore.wallets, WalletSession::isOpen).map { it.name }
            }
        }
}
