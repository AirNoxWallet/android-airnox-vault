package app.airnox.vault.ui.scan

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.airnox.vault.R
import app.airnox.vault.device.HostResolution
import app.airnox.vault.device.StaticHex
import app.airnox.vault.text.UiMessage
import app.airnox.vault.transport.HostCardUri
import app.airnox.vault.transport.HostHelloUri
import app.airnox.vault.transport.NativePeerStore
import app.airnox.vault.transport.NfcReadiness
import app.airnox.vault.transport.RadioReadiness
import app.airnox.vault.transport.RendezvousUuid
import app.airnox.vault.ui.pairing.BluetoothOffRule
import app.airnox.vault.wallet.ScannedContact
import kotlinx.coroutines.CancellationException

/** The state machine behind [ScanDesktopFlow], the phone half of the host card's QR path: scan the desktop's card,
 * decide known or unknown locally, answer with the hello, name the route. */
class ScanDesktopController internal constructor(
    private val peers: suspend () -> List<NativePeerStore.Peer>,
    private val ownStaticPub: suspend () -> ByteArray?,
    private val deriveKnownTag: (token: ByteArray, ownStaticPub: ByteArray) -> String =
        { token, own -> RendezvousUuid.forPeer(token, own) },
    private val deriveUnpairedTag: (token: ByteArray) -> String = { token -> RendezvousUuid.unpaired(token) },
    // The radio right now (the real probe is `radioReadiness`, which the flow passes).
    private val bleReadiness: () -> RadioReadiness = { RadioReadiness.USABLE },
    // This phone's NFC right now (the real probe is `nfcReadiness`, which the flow passes).
    private val nfcReadiness: () -> NfcReadiness = { NfcReadiness.ON },
    // Where a shown hello outlives this controller's screen; a new controller starts on the answer held there.
    private val hold: ScanAnswerHold = ScanAnswerHold(),
    // Whether raw bytes are one well-formed SAP frame (the real check is `SapQrCodec.isSapFrame`, which the flow passes).
    private val isSapFrame: (ByteArray) -> Boolean = { false },
    // The contact a symbol's text proposes for the address book, or null (the flow passes the code's parser and the
    // core's family check).
    private val contactOf: suspend (String) -> ScannedContact? = { null },
) {

    sealed interface Stage {
        /** The camera is up, waiting for a host card. */
        data object Scanning : Stage

        /** The hello is on screen for the desktop's webcam. [knownHex]/[knownName] name the resolved desktop (hex
         * of the full 32-byte static — the value the session must pin — and the roster's display name); both null
         * is the pair-me route. */
        data class Showing(
            val helloUri: String,
            val knownHex: String?,
            val knownName: String?,
            val card: HostCardUri.HostCard? = null,
        ) : Stage

        /** A BLE-only card: the answer is an advertisement, not a symbol, so the flow routes out at once.
         * [sessionUuid] is what a known desktop looks for, [pairUuid] what a new one does. */
        data class BleRouting(
            val knownHex: String?,
            val knownName: String?,
            val pairUuid: String,
            val sessionUuid: String,
            val card: HostCardUri.HostCard? = null,
        ) : Stage

        /** An NFC card: a desktop shows it only to pair, so a known and an unknown one both go to the NFC pairing
         * bound to [card]. [knownHex] is set when this phone is already paired with it. */
        data class NfcRouting(
            val knownHex: String?,
            val knownName: String?,
            val card: HostCardUri.HostCard,
        ) : Stage

        /** A card was read but could not be answered; [message] says why. [reset] rearms the camera. */
        data class Failed(val message: UiMessage) : Stage

        /** A BLE-only card read while this phone's Bluetooth is off. The [card] is kept: once the radio is on,
         * [bluetoothReturned] answers it with no second scan. [reset] drops it and rearms the camera. */
        data class BluetoothOff(val card: HostCardUri.HostCard) : Stage {
            val message: UiMessage get() = ScanDesktopController.BLE_OFF
        }

        /** An NFC-only card read while this phone's NFC is OFF. */
        data class NfcOff(val card: HostCardUri.HostCard) : Stage {
            val message: UiMessage get() = ScanDesktopController.NFC_OFF
        }
    }



    var stage by mutableStateOf<Stage>(hold.answer ?: Stage.Scanning)
        private set

    // The shown hello already routed out: one answer is continued once, however many taps reach it.
    private var continued: Stage.Showing? = null

    // A contact's code was handed to the address book: nothing more is read on this screen.
    private var contactRead = false

    /** Whether ANY symbol decoded on this screen that was not the desktop's card: a symbol whose TEXT the card
     * parser refused (a poster, a wifi config, the desktop's receive address) or one that came back as raw bytes
     * ([sawRawSymbol]); the evidence cannot tell them apart, so neither does the screen. */
    var sawUnrelatedSymbol by mutableStateOf(false)
        private set

    /** Whether a raw-bytes read was a well-formed SAP frame ([sawRawSymbol]): the desktop is showing a pairing or
     * session code, so it has moved past its connection code. */
    var sawProtocolFrame by mutableStateOf(false)
        private set

    /** What to tell the user about what the camera is reading, or null when there is nothing to say: a protocol
     * frame says the desktop has moved on, anything else that it is not the connection code. */
    val scanNotice: UiMessage?
        get() = when {
            stage !is Stage.Scanning || !sawUnrelatedSymbol -> null
            sawProtocolFrame -> PAST_THE_CONNECTION_CODE
            else -> NOT_THE_CONNECTION_CODE
        }

    /** A symbol decoded as raw bytes. The scanner sends here only what [isSapFrame] passes, and the check is
     * repeated: only the native header and CRC check makes it a protocol frame. */
    fun sawRawSymbol(bytes: ByteArray) {
        if (stage !is Stage.Scanning) return
        sawUnrelatedSymbol = true
        if (!sawProtocolFrame && isSapFrame(bytes)) sawProtocolFrame = true
    }

    /** Takes one decoded symbol text. A contact's code ([contactOf]) is handed to [onContact], once, and nothing is
     * read after it. It never throws on input; a roster or an identity that cannot be read lands in [Stage.Failed]. */
    suspend fun accept(text: String, onContact: (ScannedContact) -> Unit = {}) {
        if (stage !is Stage.Scanning || contactRead) return // latched — the shown hello echoes the FIRST card's token
        val card = HostCardUri.parse(text) ?: run {
            // A contact's code leaves for the address book, once: [onContact] opens it, and this screen ends.
            val contact = contactOf(text)
            if (contact != null) {
                if (stage is Stage.Scanning && !contactRead) {
                    contactRead = true
                    onContact(contact)
                }
                return
            }
            // Not a host card — keep scanning, but SAY SO. The parser's refusal is the only signal that the
            // camera is reading something else entirely (see [sawUnrelatedSymbol]).
            sawUnrelatedSymbol = true
            return
        }
        answer(card, from = Stage.Scanning)
    }

    /** The radio may be back: answer the card [Stage.BluetoothOff] kept, through exactly the decision [accept]
     * takes. Still off, nothing moves. Inert anywhere but on a kept card. */
    suspend fun bluetoothReturned() {
        val waiting = stage as? Stage.BluetoothOff ?: return
        answer(waiting.card, from = waiting)
    }

    /** Back on the screen with an NFC-only card kept ([Stage.NfcOff]): still off, nothing moves; otherwise the
     * card is answered through [accept]'s decision. Inert on any other stage. */
    suspend fun nfcReturned() {
        val waiting = stage as? Stage.NfcOff ?: return
        if (nfcReadiness() == NfcReadiness.OFF) return
        answer(waiting.card, from = waiting)
    }

    /** The decision for one parsed card, written only while the machine is still on [from]. */
    private suspend fun answer(card: HostCardUri.HostCard, from: Stage) {
        val offersQr = HostCardUri.Transport.QR in card.transports
        val offersBle = HostCardUri.Transport.BLE in card.transports
        val offersNfc = HostCardUri.Transport.NFC in card.transports
        if (!offersQr && !offersBle && !offersNfc) {
            latch(Stage.Failed(NO_USABLE_LINK), from)
            return
        }
        if (!offersQr && offersBle) {
            // BLE-only: the answer would be an advertisement, so the radio has to be usable BEFORE any
            // roster read or derivation — a refusal here needs neither, and must not depend on them.
            val radio = bleReadiness()
            if (BluetoothOffRule.offersEnable(radio)) {
                latch(Stage.BluetoothOff(card), from)
                return
            }
            refusalFor(radio)?.let { reason ->
                latch(Stage.Failed(reason), from)
                return
            }
        }
        if (!offersQr && !offersBle) {
            // NFC-only: the answer is the tap, so NFC has to be on BEFORE any roster read, as the radio above.
            when (nfcReadiness()) {
                NfcReadiness.ABSENT -> {
                    latch(Stage.Failed(NFC_ABSENT), from)
                    return
                }
                NfcReadiness.OFF -> {
                    latch(Stage.NfcOff(card), from)
                    return
                }
                NfcReadiness.ON -> Unit
            }
        }
        val roster = try {
            peers()
        } catch (e: CancellationException) {
            throw e // the screen is going down — not a failure to paint on it
        } catch (t: Throwable) {
            latch(Stage.Failed(UiMessage.ofRefusal(t, R.string.scan_could_not_read_desktops)), from)
            return
        }
        val own = try {
            ownStaticPub()
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            latch(Stage.Failed(UiMessage.ofRefusal(t, IDENTITY_NOT_READY)), from)
            return
        }
        if (own == null) {
            latch(Stage.Failed(IDENTITY_NOT_READY), from)
            return
        }
        val known = HostResolution.knownHost(roster, card.staticPub)
        // Self-authored inputs from here on (the parsed card's token, the shared derivation's tag), so a
        // throw is this side's bug — surfaced on screen rather than crashing the composition that hosts us.
        try {
            if (offersQr) {
                // QR wins when a card offers both: the phone is standing at a screen either way, and the
                // hello answers on the exact panel the desktop is watching. (Today's desktop cards carry
                // exactly one transport; the rule is pinned so a wider card cannot change the route.)
                val tag = if (known != null) deriveKnownTag(card.token, own) else deriveUnpairedTag(card.token)
                latch(
                    Stage.Showing(
                        helloUri = HostHelloUri.build(card.token, tag),
                        knownHex = known?.let { StaticHex.encode(it.staticPub) },
                        knownName = known?.name,
                        card = card,
                    ),
                    from,
                )
            } else if (!offersBle) {
                latch(
                    Stage.NfcRouting(
                        knownHex = known?.let { StaticHex.encode(it.staticPub) },
                        knownName = known?.name,
                        card = card,
                    ),
                    from,
                )
            } else {
                // The BLE answer is the advertisement itself: one shape for a known desktop, the pair-me shape for an
                // unknown one.
                latch(
                    Stage.BleRouting(
                        knownHex = known?.let { StaticHex.encode(it.staticPub) },
                        knownName = known?.name,
                        pairUuid = deriveUnpairedTag(card.token),
                        sessionUuid = deriveKnownTag(card.token, own),
                        card = card,
                    ),
                    from,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            latch(Stage.Failed(UiMessage.ofRefusal(t, R.string.scan_could_not_build_answer)), from)
        }
    }

    /** Write [next] only if the machine is STILL where this attempt started ([from]: the camera, or the kept card
     * it is answering). */
    private fun latch(next: Stage, from: Stage) {
        if (stage !== from) return
        stage = next
        if (next is Stage.Showing) hold.answer = next
    }

    /** Routes out of a shown hello: a known desktop to the session responder, an unknown one to the pairing. Inert
     * unless a hello is on the screen, and once per hello. */
    fun continueRoute(
        // Both routes carry the card: a known desktop that has forgotten this phone is paired again under it.
        onSyncWith: (staticHex: String, card: HostCardUri.HostCard?) -> Unit,
        onPairNew: (card: HostCardUri.HostCard?) -> Unit,
    ) {
        val shown = stage as? Stage.Showing ?: return
        if (continued === shown) return
        continued = shown
        hold.answer = null
        val hex = shown.knownHex
        if (hex != null) onSyncWith(hex, shown.card) else onPairNew(shown.card)
    }

    /** Route out of an NFC card, known desktop or not, to the NFC pairing bound to its card. Inert otherwise. */
    fun continueNfcRoute(onPairNewNfc: (card: HostCardUri.HostCard) -> Unit) {
        val routing = stage as? Stage.NfcRouting ?: return
        onPairNewNfc(routing.card)
    }

    /** Back to the camera (a new card will be answered afresh — the desktop may have re-minted its token). */
    fun reset() {
        stage = Stage.Scanning
        hold.answer = null
        sawUnrelatedSymbol = false
        sawProtocolFrame = false
    }

    /** Routes out of a BLE answer: a known host to the session responder, an unknown one to the pairing. Inert
     * unless a BLE answer is latched. */
    fun continueBleRoute(
        // The pair-me shape goes along on the known route too: if the desktop no longer holds this phone, the offer
        // to pair again advertises it under the same card.
        onSyncWithBle: (staticHex: String, sessionUuid: String, pairUuid: String, card: HostCardUri.HostCard?) -> Unit,
        onPairNewBle: (pairUuid: String, card: HostCardUri.HostCard?) -> Unit,
    ) {
        val routing = stage as? Stage.BleRouting ?: return
        val hex = routing.knownHex
        if (hex != null) {
            onSyncWithBle(hex, routing.sessionUuid, routing.pairUuid, routing.card)
        } else {
            onPairNewBle(routing.pairUuid, routing.card)
        }
    }

    companion object {
        /** ONE sentence for every wrong read that is not a protocol frame, and it claims nothing about what it
         * WAS. */
        val NOT_THE_CONNECTION_CODE: UiMessage = UiMessage.of(R.string.scan_not_the_connection_code)

        /** A protocol frame on the camera: the desktop is past its card, and only starting again there gets one back. */
        val PAST_THE_CONNECTION_CODE: UiMessage = UiMessage.of(R.string.scan_past_the_connection_code)
        val NO_USABLE_LINK: UiMessage = UiMessage.of(R.string.scan_no_usable_link)
        val IDENTITY_NOT_READY: UiMessage = UiMessage.of(R.string.scan_identity_not_ready)

        /** The radio refusals for a BLE-only card, each with its way forward. */
        val BLE_ABSENT: UiMessage = UiMessage.of(R.string.scan_ble_absent)
        val BLE_OFF: UiMessage = UiMessage.of(R.string.scan_ble_off)
        val BLE_NO_ADVERTISER: UiMessage = UiMessage.of(R.string.scan_ble_no_advertiser)

        /** The NFC refusals for an NFC-only card. */
        val NFC_ABSENT: UiMessage = UiMessage.of(R.string.scan_nfc_absent)
        val NFC_OFF: UiMessage = UiMessage.of(R.string.scan_nfc_off)

        /** What a BLE-only card is told for each radio state; null when the radio is usable. */
        internal fun refusalFor(radio: RadioReadiness): UiMessage? = when (radio) {
            RadioReadiness.USABLE -> null
            RadioReadiness.ABSENT -> BLE_ABSENT
            RadioReadiness.OFF -> BLE_OFF
            RadioReadiness.NO_ADVERTISER -> BLE_NO_ADVERTISER
        }
    }
}

/** Whether this stage owns the device's single link, so the card-free responder must stand down. Scanning does
 * not: standing down then would make the phone unfindable and end a running sync. */
internal fun ScanDesktopController.Stage.ownsTheLink(): Boolean = when (this) {
    ScanDesktopController.Stage.Scanning -> false
    is ScanDesktopController.Stage.Showing -> true
    is ScanDesktopController.Stage.BleRouting -> true
    is ScanDesktopController.Stage.Failed -> false
    is ScanDesktopController.Stage.BluetoothOff -> true
    is ScanDesktopController.Stage.NfcRouting -> false
    is ScanDesktopController.Stage.NfcOff -> false
}
