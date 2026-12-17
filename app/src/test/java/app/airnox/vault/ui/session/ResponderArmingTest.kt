package app.airnox.vault.ui.session

import app.airnox.vault.transport.NfcApduGate.Readiness
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When an open app may be discoverable. Every condition is pinned one at a time: none of a locked phone, a phone
 * in a pocket or an open permission dialog may advertise. */
class ResponderArmingTest {

    private fun armed(
        provisioned: Boolean = true,
        unlocked: Boolean = true,
        foreground: Boolean = true,
        permission: Boolean = true,
        anotherLink: Boolean = false,
    ) = ResponderArming.armed(provisioned, unlocked, foreground, permission, anotherLink)

    @Test
    fun theOrdinaryCaseIsArmed() {
        // A provisioned, unlocked app in front of the user with the permission already granted: findable,
        // with no trip through the menu. That is the whole promise of the row.
        assertTrue(armed())
    }

    @Test
    fun nothingToServeMeansNothingToAdvertise() {
        // No wallet yet: a desktop that found this phone could be told nothing at all.
        assertFalse(armed(provisioned = false))
    }

    @Test
    fun aLockedPhoneIsNotOnTheAir() {
        // The session cannot open without the app password, so advertising would invite a desktop into a
        // refusal — and put a locked phone on the air to be seen doing it.
        assertFalse(armed(unlocked = false))
    }

    @Test
    fun leavingTheScreenTakesTheAdvertisementWithIt() {
        // THE CONSENT ITSELF. This is what keeps (b) per-session and what makes a phone in a pocket cost
        // nothing; without it the consent has quietly moved to install time, which is shape (a).
        assertFalse(armed(foreground = false))
    }

    @Test
    fun aPermissionIsAskedForByAScreenTheUserOpened() {
        // Not by a phone that merely came back to the foreground: the gate that asks renders its own UI, and
        // it would render over whatever the user was actually doing.
        assertFalse(armed(permission = false))
    }

    @Test
    fun anotherLinkOwnsTheDevice() {
        // The card-routed responder, a pairing, a QR session, the TCP bridge: this device serves ONE session at a
        // time, and an armed responder underneath one of them would advertise a second peripheral for the same phone
        // and race it for the same slot.
        assertFalse(armed(anotherLink = true))
    }

    @Test
    fun onlyAQuestionTakesTheScreen() {
        // Armed and unseen is the normal state — a desktop reading addresses is not the user's business.
        assertFalse(ResponderArming.comesForward(deviceIsAsking = false, alreadyShown = false))
        // ...but something the desktop is WAITING on has to be answered, and burying it is how it gets
        // answered without being read.
        assertTrue(ResponderArming.comesForward(deviceIsAsking = true, alreadyShown = false))
        // Already the visible screen: there is nothing to bring forward, and saying otherwise would re-enter
        // the same destination on every recomposition.
        assertFalse(ResponderArming.comesForward(deviceIsAsking = true, alreadyShown = true))
    }

    private fun shown(screen: Boolean = true, unlocked: Boolean = true, foreground: Boolean = true) =
        ResponderArming.shown(responderIsTheScreen = screen, unlocked = unlocked, foreground = foreground)

    @Test
    fun theResponderTheUserOpenedIsShown() {
        // "Findable to desktops" opened by hand, or brought forward by a question: that screen IS the responder.
        assertTrue(shown())
        assertFalse(shown(screen = false))
    }

    @Test
    fun aLockedPhoneShowsNoResponder() {
        // The responder is a sibling of the lock gate, not a branch of it: shown while locked, it would put peer
        // details and a Done button on top of the lock screen after an auto-lock.
        assertFalse(shown(unlocked = false))
    }

    @Test
    fun aShownResponderLeavesWithTheApp() {
        // An open screen is consent only while the app is in front of the user: a host left in the background must
        // not advertise or serve.
        assertFalse(shown(foreground = false))
    }

    @Test
    fun theNfcCardServesOnTheSameConsentAndSaysWhyNot() {
        fun nfc(provisioned: Boolean = true, unlocked: Boolean = true, foreground: Boolean = true, other: Boolean = false) =
            ResponderArming.nfcReadiness(provisioned, unlocked, foreground, other)
        assertEquals(Readiness.ARMED, nfc())
        assertEquals(Readiness.LOCKED, nfc(provisioned = false))
        assertEquals(Readiness.LOCKED, nfc(unlocked = false))
        assertEquals(Readiness.LOCKED, nfc(unlocked = false, foreground = false))
        assertEquals(Readiness.BACKGROUND, nfc(foreground = false))
        assertEquals(Readiness.BACKGROUND, nfc(other = true))
    }

    @Test
    fun theWalletChoiceAfterAPairingSaysNoWalletIsChosenYetOnlyInFrontAndUnlocked() {
        fun nfc(unlocked: Boolean = true, foreground: Boolean = true, other: Boolean = true, choice: Boolean = true) =
            ResponderArming.nfcReadiness(true, unlocked, foreground, other, walletChoiceOpen = choice)
        // The grant step owns the link (another link is open) and still says why the card does not serve.
        assertEquals(Readiness.WALLET_CHOICE, nfc())
        assertEquals(Readiness.WALLET_CHOICE, nfc(other = false))
        assertEquals(Readiness.LOCKED, nfc(unlocked = false))
        assertEquals(Readiness.BACKGROUND, nfc(foreground = false))
        assertEquals(Readiness.BACKGROUND, nfc(choice = false))
        assertEquals(Readiness.ARMED, nfc(other = false, choice = false))
    }
}
