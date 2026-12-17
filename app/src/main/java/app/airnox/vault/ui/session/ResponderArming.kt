package app.airnox.vault.ui.session

import app.airnox.vault.transport.NfcApduGate

/** When this phone is findable, and when what found it takes the screen. Only while the app is open, in front of
 * the user and unlocked ([armed]); never persisted, and never from a pocket. */
object ResponderArming {

    /** Whether the card-free responder runs: there is a wallet, the app is unlocked and in front, the permission
     * is held, and no other screen owns the link. */
    fun armed(
        provisioned: Boolean,
        unlocked: Boolean,
        foreground: Boolean,
        bluetoothPermissionHeld: Boolean,
        anotherLinkIsOpen: Boolean,
    ): Boolean = provisioned && unlocked && foreground && bluetoothPermissionHeld && !anotherLinkIsOpen

    /** Whether the NFC card serves, and what a desktop's reader is told when it does not. The same consent as
     * [armed] (provisioned, unlocked, in front, no other link) without the Bluetooth permission: the card answers
     * only a reader the phone was laid on. */
    fun nfcReadiness(
        provisioned: Boolean,
        unlocked: Boolean,
        foreground: Boolean,
        anotherLinkIsOpen: Boolean,
        walletChoiceOpen: Boolean = false,
    ): NfcApduGate.Readiness = when {
        !provisioned || !unlocked -> NfcApduGate.Readiness.LOCKED
        !foreground -> NfcApduGate.Readiness.BACKGROUND
        walletChoiceOpen -> NfcApduGate.Readiness.WALLET_CHOICE
        anotherLinkIsOpen -> NfcApduGate.Readiness.BACKGROUND
        else -> NfcApduGate.Readiness.ARMED
    }

    /** Whether an armed-but-unseen responder should take the screen NOW. */
    fun comesForward(deviceIsAsking: Boolean, alreadyShown: Boolean): Boolean =
        deviceIsAsking && !alreadyShown

    /** Whether the responder is the SCREEN the user is looking at: they opened "Findable to desktops", or a
     * question brought it forward. */
    fun shown(responderIsTheScreen: Boolean, unlocked: Boolean, foreground: Boolean): Boolean =
        responderIsTheScreen && unlocked && foreground
}
