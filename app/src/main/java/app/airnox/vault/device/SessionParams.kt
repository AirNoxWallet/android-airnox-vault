package app.airnox.vault.device

import app.airnox.vault.R
import app.airnox.vault.text.UiMessage
import app.airnox.vault.transport.SapQrCodec

/** The link parameters every transport of this device shares, so one transport cannot advertise or accept what
 * another refuses. The per-frame budget is not here: it belongs to the link. */
object SessionParams {

    /** This device's advertised meta-schema range. Both ends intersect; the overlap must be non-empty. */
    const val SCHEMA_MIN: Int = 2
    const val SCHEMA_MAX: Int = 5

    /** The cap on ONE reassembled message, on every transport. A larger message is refused, not truncated. */
    const val MAX_MESSAGE_SIZE: Int = 256 * 1024

    /** The QR error-correction level BOTH ends run at. It fixes the frame budget, so the two must agree: a desktop
     * at M and a device at Q would size their chunkers differently and never reassemble. */
    val QR_ECC: SapQrCodec.Ecc = SapQrCodec.Ecc.M

    /** The cadence a RADIO flow drives its controller at. It is not a frame time: a BLE responder shows nothing,
     * so this is only how often [app.airnox.vault.ui.session.BleSessionResponderFlow] ticks its controller. */
    const val TICK_MS: Long = 200L

    /** How long one animated QR frame is shown, in milliseconds: the default of a setting. The camera is polled on
     * the same tick, so a longer frame is also a slower poll. */
    const val QR_TICK_MS: Long = 300L

    /** The name a desktop gets in the roster when the user does not type one. */
    const val DEFAULT_PEER_NAME: String = "AirNox Wallet"

    // ── The refusals every link surface shares ───────────────────────────────────────────────────────────
    // One wording per condition: a user who meets the same refusal over QR and over BLE must read the same
    // sentence, or they will believe the two links failed for different reasons.

    /** No app password is held: the AirGap identity is sealed and nothing can be opened. */
    val LOCKED: UiMessage = UiMessage.of(R.string.link_locked)

    /** The roster holds no desktop, so there is no peer static to pin a session to. */
    val NOT_PAIRED: UiMessage = UiMessage.of(R.string.link_not_paired)

    /** The single session slot is taken (a pairing or another session) — refused, never queued. The
     *  fallback wording, for when the holder cannot be named (the slot freed between the refusal and the
     *  question — prefer [busyWith] / [BUSY_PAIRING] wherever the occupant is known). */
    val BUSY: UiMessage = UiMessage.of(R.string.link_busy)

    /** The slot is held by a PAIRING in progress. A pairing has no verified peer yet, so no name — and no
     *  claim about WHOSE it is either: in the keep-for-SAS case the pairing on the slot is with the very
     *  computer being refused. */
    val BUSY_PAIRING: UiMessage = UiMessage.of(R.string.link_busy_pairing)

    /** The slot is held by a session with a named desktop. */
    fun busyWith(name: String?): UiMessage =
        if (name.isNullOrBlank()) {
            // A WHOLE sentence of its own, not this one with a noun substituted: where "another
            // computer" sits in the sentence, and how it declines, is the language's decision.
            UiMessage.of(R.string.link_busy_with_unnamed)
        } else {
            UiMessage.of(R.string.link_busy_with, name)
        }

    /** A desktop was NAMED (by the user's pick, or later by a host card) that this phone has no record of. */
    val NOT_THIS_DESKTOP: UiMessage = UiMessage.of(R.string.link_not_this_desktop)
}
