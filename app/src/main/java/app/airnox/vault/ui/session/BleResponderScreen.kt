package app.airnox.vault.ui.session

import androidx.annotation.StringRes
import app.airnox.vault.R
import app.airnox.vault.device.StallPhase
import app.airnox.vault.ui.components.HelpTopic

/** WHICH of the two BLE responder screens is running, and everything that differs between them. They share one
 * composable ([BleSessionRunning]) and one controller, and only these things change: the scaffold title and its
 * help topic, whether an ended session re-arms by itself, and what the screen says while it waits. */
internal enum class BleResponderScreen(
    @StringRes val title: Int,
    /** An ended session rebuilds its responder by itself ([BleSessionReArm.afterSessionEnd]). */
    val rearmsAfterEnd: Boolean,
    /** What waiting again after an ended session advertises ([BleSessionReArm.waitAgain]). */
    val waitsAgainAs: WaitAgainAs,
    /** Every outcome notice takes itself down after a minute, and Done takes it down at once
     *  ([BleSessionReArm.noticeExpires]). */
    val clearsNotices: Boolean,
    /** What the screen explains while it is waiting or serving. */
    @StringRes val waitingHint: Int,
    /** The help topic on the title row that carries the why the short [waitingHint] leaves out, if any. */
    val help: HelpTopic?,
    /** The status line while it is findable and nothing has connected — see [BleSessionStatusLine]. */
    @StringRes val waitingLine: Int,
    /** Whether a desktop that never comes may be answered with an offer to PAIR AGAIN ([HandshakeWait]). Only a
     * screen scanned into a card window has a pair-me shape to hand back. */
    val offersPairAgain: Boolean,
    /** How long it waits for a first desktop, if it gives up at all ([BleSessionResponderController.awaitCentral]). */
    val unanswered: StallPhase?,
    /** A desktop that stopped driving the link sends the screen away with a notice, rather than to its own ending. */
    val stallLeaves: Boolean,
) {
    /** Reached by scanning a host card for ONE operation; the copy speaks of the sync the user just started. */
    CardRouted(
        title = R.string.session_ble_card_routed_title,
        rearmsAfterEnd = true,
        waitsAgainAs = WaitAgainAs.CardFree,
        clearsNotices = false,
        waitingHint = R.string.session_ble_card_routed_hint,
        help = null,
        waitingLine = R.string.session_ble_card_routed_waiting,
        // Scanned from a card: if the desktop no longer holds this phone, that card's pair-me shape is what it will
        // answer.
        offersPairAgain = true,
        // Scanned for one operation: a desktop that never comes, or goes silent, leaves it where the scan began.
        unanswered = StallPhase.BLE_CARD_UNANSWERED,
        stallLeaves = true,
    ),

    /** The card-free responder: it runs while the app is in front of the user, serves any paired desktop, and the
     * service name it advertises changes every few minutes. This screen shows its state and its questions. */
    CardFree(
        title = R.string.session_ble_card_free_title,
        rearmsAfterEnd = true,
        // Its shape IS the card-free one: a fresh endpoint here, re-keyed to the bucket, is the card-free responder.
        waitsAgainAs = WaitAgainAs.SameShape,
        clearsNotices = true,
        // The load-bearing promise stays the LAST sentence of the resource, word for word — the copy test
        // pins both screens on it — and it is still true of a screen that now comes forward by itself when
        // a desktop asks. The rest (no scan, no need to stay, the rotating name) is the help topic's.
        waitingHint = R.string.session_ble_card_free_hint,
        help = HelpTopic.FINDABLE,
        // Not "to finish onboarding": there is no onboarding here, and no ONE desktop either. This screen
        // stands open for any of them, over and over.
        waitingLine = R.string.session_ble_card_free_waiting,
        // No card, so no pair-me shape to hand back — and waiting for a desktop that may never come is what this
        // screen is FOR. An offer here would surface under whatever the user is doing, about nobody in particular.
        offersPairAgain = false,
        // Waiting for desktops is what it is for; a stalled session ends here and the responder waits again.
        unanswered = null,
        stallLeaves = false,
    ),
}

/** What an ENDED session advertises when it waits again ("Wait for another", or by itself after
 * [BleSessionReArm.REARM_AFTER_END_MS]). */
internal enum class WaitAgainAs {
    /** A fresh endpoint under this screen's own service uuid: the screen stays and rebuilds its controller. */
    SameShape,

    /** Closes this screen's endpoint and hands the link to the always-on responder, which every paired desktop
     * listens for. */
    CardFree,
}
