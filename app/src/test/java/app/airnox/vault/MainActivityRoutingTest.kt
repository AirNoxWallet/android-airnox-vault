package app.airnox.vault

import app.airnox.vault.transport.HostCardUri
import app.airnox.vault.ui.address.HomeDestination
import app.airnox.vault.ui.pairing.PairingTransport
import app.airnox.vault.ui.shell.WorkspaceTab
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which screen each navigation control opens: the three bottom-bar tabs and the navigation drawer's destinations.
 * Every arm is pinned, because a later insertion in such a table shifts a neighbour silently. */
class MainActivityRoutingTest {

    @Test
    fun everyTabOpensItsOwnScreen() {
        assertEquals(RootScreen.Wallets, rootFor(WorkspaceTab.WALLETS))
        assertEquals(RootScreen.ScanDesktop, rootFor(WorkspaceTab.SCAN))
        assertEquals(RootScreen.Pairing, rootFor(WorkspaceTab.DEVICES))
        val screens = WorkspaceTab.entries.map { rootFor(it) }
        assertEquals("two tabs pointing at one screen read as 'the tab does nothing'", screens.size, screens.toSet().size)
    }

    @Test
    fun everyMenuDestinationOpensItsOwnScreen() {
        assertEquals(RootScreen.Addresses, rootFor(HomeDestination.Addresses))
        assertEquals(RootScreen.BleScheduled, rootFor(HomeDestination.WaitForDesktop))
        assertEquals(RootScreen.Settings, rootFor(HomeDestination.Settings))
        assertEquals(RootScreen.Journal, rootFor(HomeDestination.Journal))
        assertEquals(RootScreen.Contacts, rootFor(HomeDestination.Contacts))
        val screens = HomeDestination.entries.map { rootFor(it) }
        assertEquals(screens.size, screens.toSet().size)
    }

    @Test
    fun neitherResponderIsReachableFromATabOrTheMenu() {
        // Both session responders are reached only through the card routes and the continuation after a pairing,
        // never from the menu.
        for (root in WorkspaceTab.entries.map { rootFor(it) } + HomeDestination.entries.map { rootFor(it) }) {
            assertTrue("$root must not be a navigable destination", root != RootScreen.BleSession)
            assertTrue("$root must not be a navigable destination", root != RootScreen.Session)
        }
        // The card-free responder is the one exception: it derives the window it advertises into, so it needs no
        // card.
        assertEquals(RootScreen.BleScheduled, rootFor(HomeDestination.WaitForDesktop))
    }

    @Test
    fun aScreenInsideATabHighlightsThatTab() {
        assertEquals(WorkspaceTab.WALLETS, tabFor(RootScreen.Wallets))
        // The address tree is the Wallets tab's other destination until the chain/address screens host it.
        assertEquals(WorkspaceTab.WALLETS, tabFor(RootScreen.Addresses))
        assertEquals(WorkspaceTab.SCAN, tabFor(RootScreen.ScanDesktop))
        assertEquals(WorkspaceTab.DEVICES, tabFor(RootScreen.Pairing))
    }

    @Test
    fun aScreenThatBelongsToNoTabClaimsNone() {
        // Settings, the responder's status view and the journal are reached from the menu; highlighting a tab the
        // user is not on would be a claim about where they are.
        assertNull(tabFor(RootScreen.Settings))
        assertNull(tabFor(RootScreen.Journal))
        assertNull(tabFor(RootScreen.BleScheduled))
        assertNull(tabFor(RootScreen.Session))
        assertNull(tabFor(RootScreen.BleSession))
        assertNull(tabFor(RootScreen.AddWallet))
        assertNull(tabFor(RootScreen.About))
        assertNull(tabFor(RootScreen.Contacts))
    }

    @Test
    fun aScreenAboutTheWholeAppLightsNoTabAndAddingAWalletLightsTheLast() {
        val wholeApp = listOf(
            RootScreen.Settings, RootScreen.BleScheduled, RootScreen.Journal, RootScreen.Session, RootScreen.BleSession,
            RootScreen.About, RootScreen.Contacts,
        )
        for (root in wholeApp) {
            assertNull("$root", litTabFor(root, WorkspaceTab.DEVICES))
        }
        assertEquals(WorkspaceTab.DEVICES, litTabFor(RootScreen.AddWallet, WorkspaceTab.DEVICES))
        for (root in listOf(RootScreen.Wallets, RootScreen.Addresses, RootScreen.ScanDesktop, RootScreen.Pairing)) {
            assertEquals("a tab's own screen lights it: $root", tabFor(root), litTabFor(root, WorkspaceTab.DEVICES))
        }
        assertEquals(WorkspaceTab.WALLETS, litTabFor(RootScreen.Addresses, WorkspaceTab.SCAN))
    }

    @Test
    fun `a tap on the lit tab pops, and a tap on any other navigates`() {
        // The case that makes this a table rather than an `if`: the address tree sits UNDER the Wallets tab and is
        // not its root, so tapping Wallets from there must NAVIGATE.
        assertEquals(TabTap.Navigate(RootScreen.Wallets), tabTapFor(WorkspaceTab.WALLETS, RootScreen.Addresses))

        // Each tab, tapped while on its own root: a pop.
        WorkspaceTab.entries.forEach { tab ->
            assertEquals(
                "tapping the lit $tab must pop",
                TabTap.PopToRoot,
                tabTapFor(tab, rootFor(tab)),
            )
        }

        // Each tab, tapped from another tab's root: a navigation to its own root.
        WorkspaceTab.entries.forEach { tab ->
            WorkspaceTab.entries.filter { it != tab }.forEach { other ->
                assertEquals(
                    "tapping $tab from $other must navigate",
                    TabTap.Navigate(rootFor(tab)),
                    tabTapFor(tab, rootFor(other)),
                )
            }
        }
    }

    @Test
    fun `a tap from a screen that belongs to no tab navigates`() {
        // Settings, the responder's status view, the add-wallet flow: the bar keeps the LAST tab lit while
        // the user is on them, so a tap on that still-lit tab has to take them back to it rather than pop
        // a flow that is not on screen.
        listOf(
            RootScreen.Settings,
            RootScreen.Journal,
            RootScreen.Contacts,
            RootScreen.BleScheduled,
            RootScreen.Session,
            RootScreen.BleSession,
            RootScreen.AddWallet,
        ).forEach { root ->
            WorkspaceTab.entries.forEach { tab ->
                assertEquals(
                    "from $root, tapping $tab must navigate",
                    TabTap.Navigate(rootFor(tab)),
                    tabTapFor(tab, root),
                )
            }
        }
    }

    @Test
    fun shareAndSyncOverBluetoothWaitsAsTheCardFreeResponder() {
        // The person chooses wallets before the sync can start, so the card's shape is stale by then: the
        // continuation is the card-free responder, whose scheduled shape the desktop's continuation also listens for.
        assertEquals(RootScreen.BleScheduled, rootAfterGrant(PairingTransport.BLE))
        // Over QR the desktop starts the sync with its own code; the phone opens the QR session to read it.
        assertEquals(RootScreen.Session, rootAfterGrant(PairingTransport.QR))
    }

    @Test
    fun aSessionScreenIsNotWhereAnUnlockLands() {
        // The lock closed the link each of these owned: coming back would re-open a camera or re-air a card shape.
        for (session in listOf(RootScreen.Session, RootScreen.BleSession)) {
            assertEquals("$session after an unlock", RootScreen.ScanDesktop, rootAfterUnlock(session, WorkspaceTab.SCAN))
            assertEquals("$session after an unlock", RootScreen.Pairing, rootAfterUnlock(session, WorkspaceTab.DEVICES))
        }
    }

    @Test
    fun everyOtherScreenIsKeptAcrossAnUnlock() {
        val sessions = setOf(RootScreen.Session, RootScreen.BleSession)
        for (root in RootScreen.entries.filter { it !in sessions }) {
            assertEquals("$root is kept", root, rootAfterUnlock(root, WorkspaceTab.WALLETS))
        }
    }

    @Test
    fun `the scanned card survives as saved text, and nothing else reads back as a card`() {
        val card = HostCardUri.HostCard(ByteArray(32) { 1 }, ByteArray(16) { 2 }, listOf(HostCardUri.Transport.NFC))
        val back = cardOfSaved(savedCard(card))!!
        assertArrayEquals(card.staticPub, back.staticPub)
        assertArrayEquals(card.token, back.token)
        assertNull(savedCard(null))
        assertNull(cardOfSaved(null))
        assertNull(cardOfSaved("abcd"))
        assertNull(cardOfSaved("not hex"))
    }
    @Test
    fun aboutOwnsNoLink() {
        assertFalse(anotherLinkIsOpen(RootScreen.About, pairingLinkOpen = true, scanLinkOpen = true, nfcPairingWaits = true))
    }
}
