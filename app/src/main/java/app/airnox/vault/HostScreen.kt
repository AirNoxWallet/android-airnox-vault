package app.airnox.vault

import app.airnox.vault.ui.session.NfcHeldRequests

/** What an NFC session holds for a person, as the host's screen choice reads it: the held signature's token, a
 * signature this build cannot read, the held address's token, an address it cannot read, and whether an outcome
 * notice is up. */
internal data class NfcHeld(
    val signToken: Long? = null,
    val signFault: Boolean = false,
    val verifyToken: Long? = null,
    val verifyFault: Boolean = false,
    val notice: Boolean = false,
)

/** The facts of [held] the host's screen choice reads. Reads snapshot state: call inside `snapshotFlow`. */
internal fun nfcHeldOf(held: NfcHeldRequests): NfcHeld = NfcHeld(
    signToken = held.confirm?.request?.token,
    signFault = held.confirm?.fault != null,
    verifyToken = held.verify?.request?.token,
    verifyFault = held.verify?.fault != null,
    notice = held.confirm?.decision != null || held.verify?.outcome != null,
)

/** The one screen the host's container shows, and so the lifetime of what it composes: a change of screen ends the
 * old one's view before the new one is built. A held signature or address is keyed by its token, so a new request
 * builds a new screen. */
internal sealed interface HostScreen {
    val tag: String

    data class Gate(val gate: HostGate) : HostScreen {
        override val tag: String get() = "gate:${gate.name}"
    }

    data class NfcSign(val token: Long) : HostScreen {
        override val tag: String get() = "nfc-sign:$token"
    }

    data object NfcSignFault : HostScreen {
        override val tag: String get() = "nfc-sign-fault"
    }

    data class NfcVerify(val token: Long) : HostScreen {
        override val tag: String get() = "nfc-verify:$token"
    }

    data object NfcVerifyFault : HostScreen {
        override val tag: String get() = "nfc-verify-fault"
    }

    data object NfcNotice : HostScreen {
        override val tag: String get() = "nfc-notice"
    }

    data class Root(val root: RootScreen) : HostScreen {
        override val tag: String get() = "root:${root.name}"
    }
}

/** The screen for [state] and what an NFC session [held]. A gate covers everything; in the workspace a held
 * signature comes first, then its fault, the held address, its fault, an outcome notice, and only then the root
 * screen, which the card keeps serving under them (the arming rule reads the root, not the screen). */
internal fun hostScreenOf(state: HostState, held: NfcHeld): HostScreen {
    if (state.gate != HostGate.WORKSPACE) return HostScreen.Gate(state.gate)
    return when {
        held.signToken != null -> HostScreen.NfcSign(held.signToken)
        held.signFault -> HostScreen.NfcSignFault
        held.verifyToken != null -> HostScreen.NfcVerify(held.verifyToken)
        held.verifyFault -> HostScreen.NfcVerifyFault
        held.notice -> HostScreen.NfcNotice
        else -> HostScreen.Root(state.route.root)
    }
}

/** Whether the navigation drawer may open, or stay open, over [screen]: only over a root screen that draws the
 * burger (a tab's, a drawer destination's, About's) with the card-free responder hidden ([responderShown] false). */
internal fun drawerStaysOpenOver(screen: HostScreen, responderShown: Boolean): Boolean {
    if (screen !is HostScreen.Root || responderShown) return false
    return when (screen.root) {
        RootScreen.Wallets, RootScreen.ScanDesktop, RootScreen.Pairing, RootScreen.Addresses, RootScreen.Journal,
        RootScreen.Settings, RootScreen.About, RootScreen.Contacts,
        -> true
        // The responder's status view is the responder itself; the sessions and adding a wallet draw no chrome.
        RootScreen.BleScheduled, RootScreen.Session, RootScreen.BleSession, RootScreen.AddWallet -> false
    }
}

/** The screen [HostScreen.tag] wrote; null for a tag that names none. */
internal fun hostScreenOfTag(tag: String?): HostScreen? {
    val kind = tag?.substringBefore(':') ?: return null
    val value = tag.substringAfter(':', missingDelimiterValue = "")
    return when (kind) {
        "gate" -> HostGate.entries.firstOrNull { it.name == value }?.let { HostScreen.Gate(it) }
        "nfc-sign" -> value.toLongOrNull()?.let { HostScreen.NfcSign(it) }
        "nfc-sign-fault" -> HostScreen.NfcSignFault.takeIf { tag == it.tag }
        "nfc-verify" -> value.toLongOrNull()?.let { HostScreen.NfcVerify(it) }
        "nfc-verify-fault" -> HostScreen.NfcVerifyFault.takeIf { tag == it.tag }
        "nfc-notice" -> HostScreen.NfcNotice.takeIf { tag == it.tag }
        "root" -> RootScreen.entries.firstOrNull { it.name == value }?.let { HostScreen.Root(it) }
        else -> null
    }
}
