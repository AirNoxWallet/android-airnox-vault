package app.airnox.vault

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When something else holds the device's single link, so the always-on card-free responder stands down. */
class LinkOwnershipTest {

    private fun open(
        root: RootScreen,
        pairing: Boolean = false,
        scan: Boolean = false,
        nfcWaits: Boolean = false,
    ) = anotherLinkIsOpen(root, pairing, scan, nfcWaits)

    @Test
    fun `the NFC tap step stands the BLE responder down, only while the pairing flow is the screen`() {
        // The card itself is computed without it: that step's link IS the card.
        assertTrue(open(RootScreen.Pairing, nfcWaits = true))
        assertFalse(open(RootScreen.Pairing))
        assertFalse(open(RootScreen.Wallets, nfcWaits = true))
    }

    @Test
    fun `the screens that open a link of their own always count`() {
        assertTrue(open(RootScreen.Session))
        assertTrue(open(RootScreen.BleSession))
    }

    @Test
    fun `a tab that is merely open counts for nothing`() {
        // THE BOTTOM-BAR CASE. A parked Devices or Scan tab must not cost findability, and tapping either
        // must not tear down a session that is mid-sync. The roster writes on the peers screens already
        // fail loud on a busy slot, and a viewfinder opens nothing.
        assertFalse(open(RootScreen.Pairing))
        assertFalse(open(RootScreen.ScanDesktop))
    }

    @Test
    fun `a pairing that is opening or open counts`() {
        // Covers both halves the flow reports: the ~1 s before the arrival reaches the step that owns the
        // link, and every step from there on.
        assertTrue(open(RootScreen.Pairing, pairing = true))
    }

    @Test
    fun `a scan that has answered a card counts`() {
        // Past the viewfinder the screen is showing a hello a desktop is about to connect on, or already
        // handing off to a responder.
        assertTrue(open(RootScreen.ScanDesktop, scan = true))
    }

    @Test
    fun `each flow's report speaks only for its own screen`() {
        // A stale report must not disarm the responder from a tab that flow is not even on.
        assertFalse(open(RootScreen.Wallets, pairing = true, scan = true))
        assertFalse(open(RootScreen.Addresses, pairing = true, scan = true))
        assertFalse(open(RootScreen.Settings, pairing = true, scan = true))
        assertFalse(open(RootScreen.Journal, pairing = true, scan = true))
        assertFalse(open(RootScreen.Contacts, pairing = true, scan = true))
        assertFalse(open(RootScreen.ScanDesktop, pairing = true))
        assertFalse(open(RootScreen.Pairing, scan = true))
    }

    @Test
    fun `the responder's own screen never counts against it`() {
        // BleScheduled IS this responder, made visible; counting it would stand the screen down for being
        // the screen.
        assertFalse(open(RootScreen.BleScheduled))
        assertFalse(open(RootScreen.Wallets))
        assertFalse(open(RootScreen.AddWallet))
    }
}
