package app.airnox.vault

import app.airnox.vault.ui.about.AboutFragment
import app.airnox.vault.ui.contacts.ContactsFragment
import app.airnox.vault.ui.lock.DeviceLockRequiredFragment
import app.airnox.vault.ui.lock.LockFragment
import app.airnox.vault.ui.address.AddressFragment
import app.airnox.vault.ui.journal.JournalFragment
import app.airnox.vault.ui.onboarding.AddWalletFragment
import app.airnox.vault.ui.onboarding.FirstRunFragment
import app.airnox.vault.ui.settings.SettingsFragment
import app.airnox.vault.ui.wallets.WalletsFragment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which one screen the host shows ([hostScreenOf]), and the tag its fragment is found by again
 * ([hostScreenOfTag]). */
class HostScreenTest {

    private val workspace = HostState(inputs = HostInputs(provisioned = true, vaultOpen = true, deviceSecure = true))

    @Test
    fun aGateCoversEveryHeldRequestAndTheRoot() {
        val everything = NfcHeld(signToken = 1L, signFault = true, verifyToken = 2L, verifyFault = true, notice = true)
        assertEquals(
            HostScreen.Gate(HostGate.LOCKED),
            hostScreenOf(workspace.copy(inputs = workspace.inputs.copy(vaultOpen = false)), everything),
        )
        assertEquals(
            HostScreen.Gate(HostGate.ONBOARDING),
            hostScreenOf(HostState(inputs = HostInputs(deviceSecure = true)), everything),
        )
        assertEquals(HostScreen.Gate(HostGate.DEVICE_LOCK_REQUIRED), hostScreenOf(HostState(), everything))
    }

    @Test
    fun heldRequestsComeInTheirOrderOverTheRoot() {
        var held = NfcHeld(signToken = 7L, signFault = true, verifyToken = 9L, verifyFault = true, notice = true)
        assertEquals(HostScreen.NfcSign(7L), hostScreenOf(workspace, held))
        held = held.copy(signToken = null)
        assertEquals(HostScreen.NfcSignFault, hostScreenOf(workspace, held))
        held = held.copy(signFault = false)
        assertEquals(HostScreen.NfcVerify(9L), hostScreenOf(workspace, held))
        held = held.copy(verifyToken = null)
        assertEquals(HostScreen.NfcVerifyFault, hostScreenOf(workspace, held))
        held = held.copy(verifyFault = false)
        assertEquals(HostScreen.NfcNotice, hostScreenOf(workspace, held))
        held = held.copy(notice = false)
        assertEquals(HostScreen.Root(RootScreen.Wallets), hostScreenOf(workspace, held))
    }

    @Test
    fun theRootScreenIsTheRoutesRoot() {
        for (root in RootScreen.entries) {
            val state = workspace.copy(route = workspace.route.copy(root = root))
            assertEquals(HostScreen.Root(root), hostScreenOf(state, NfcHeld()))
        }
    }

    @Test
    fun aNewTokenIsANewScreen() {
        val one = hostScreenOf(workspace, NfcHeld(signToken = 1L))
        val two = hostScreenOf(workspace, NfcHeld(signToken = 2L))
        assertEquals("nfc-sign:1", one.tag)
        assertEquals("nfc-sign:2", two.tag)
        assertEquals("nfc-verify:3", hostScreenOf(workspace, NfcHeld(verifyToken = 3L)).tag)
    }

    @Test
    fun everyScreenHasItsOwnTagAndReadsBackFromIt() {
        val screens = HostGate.entries.map { HostScreen.Gate(it) } +
            RootScreen.entries.map { HostScreen.Root(it) } +
            listOf(
                HostScreen.NfcSign(-5L),
                HostScreen.NfcSign(Long.MAX_VALUE),
                HostScreen.NfcSignFault,
                HostScreen.NfcVerify(0L),
                HostScreen.NfcVerifyFault,
                HostScreen.NfcNotice,
            )
        assertEquals("two screens under one tag would keep the wrong one", screens.size, screens.map { it.tag }.toSet().size)
        for (screen in screens) assertEquals(screen.tag, screen, hostScreenOfTag(screen.tag))
    }

    @Test
    fun aTagThatNamesNoScreenReadsAsNone() {
        for (tag in listOf(null, "", "root", "root:", "root:Nowhere", "gate:OPEN", "nfc-sign:", "nfc-sign:x",
            "nfc-verify:1.5", "nfc-notice:1", "nfc-sign-fault:", "nfc-verify-fault:2", "screen:Wallets")) {
            assertNull(tag, hostScreenOfTag(tag))
        }
    }

    @Test
    fun anXmlScreenIsShownByItsOwnFragmentAndEveryOtherByTheComposeHost() {
        val own = mapOf(
            HostScreen.Root(RootScreen.Settings) to SettingsFragment::class.java,
            HostScreen.Root(RootScreen.Journal) to JournalFragment::class.java,
            HostScreen.Root(RootScreen.Wallets) to WalletsFragment::class.java,
            HostScreen.Root(RootScreen.Addresses) to AddressFragment::class.java,
            HostScreen.Root(RootScreen.About) to AboutFragment::class.java,
            HostScreen.Root(RootScreen.AddWallet) to AddWalletFragment::class.java,
            HostScreen.Root(RootScreen.Contacts) to ContactsFragment::class.java,
            HostScreen.Gate(HostGate.ONBOARDING) to FirstRunFragment::class.java,
            HostScreen.Gate(HostGate.LOCKED) to LockFragment::class.java,
            HostScreen.Gate(HostGate.DEVICE_LOCK_REQUIRED) to DeviceLockRequiredFragment::class.java,
        )
        own.forEach { (screen, fragment) -> assertEquals(screen.tag, fragment, fragmentClassOf(screen)) }
        val others = RootScreen.entries.map { HostScreen.Root(it) } + HostGate.entries.map { HostScreen.Gate(it) } +
            listOf(HostScreen.NfcSign(1L), HostScreen.NfcSignFault, HostScreen.NfcVerify(2L), HostScreen.NfcVerifyFault, HostScreen.NfcNotice)
        others.filter { it !in own }.forEach { assertEquals(it.tag, HostScreenFragment::class.java, fragmentClassOf(it)) }
    }

    @Test
    fun theDrawerStaysOpenOnlyOverAScreenThatDrawsTheBurgerWithTheResponderHidden() {
        val withBurger = setOf(
            RootScreen.Wallets, RootScreen.ScanDesktop, RootScreen.Pairing, RootScreen.Addresses, RootScreen.Journal,
            RootScreen.Settings, RootScreen.About, RootScreen.Contacts,
        )
        for (root in RootScreen.entries) {
            assertEquals("$root", root in withBurger, drawerStaysOpenOver(HostScreen.Root(root), responderShown = false))
            assertFalse("$root under the responder", drawerStaysOpenOver(HostScreen.Root(root), responderShown = true))
        }
        // A device operation, adding a wallet and the responder's own view have no chrome to open it from.
        for (root in listOf(RootScreen.Session, RootScreen.BleSession, RootScreen.AddWallet, RootScreen.BleScheduled)) {
            assertFalse("$root", drawerStaysOpenOver(HostScreen.Root(root), responderShown = false))
        }
        val others = HostGate.entries.map { HostScreen.Gate(it) } +
            listOf(HostScreen.NfcSign(1L), HostScreen.NfcSignFault, HostScreen.NfcVerify(2L), HostScreen.NfcVerifyFault, HostScreen.NfcNotice)
        for (screen in others) assertFalse(screen.tag, drawerStaysOpenOver(screen, responderShown = false))
    }
}
