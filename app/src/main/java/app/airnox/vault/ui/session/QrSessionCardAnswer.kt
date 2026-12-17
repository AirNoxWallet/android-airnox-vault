package app.airnox.vault.ui.session

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.airnox.vault.R
import app.airnox.vault.text.UiMessage
import app.airnox.vault.transport.HostCardUri
import app.airnox.vault.transport.HostHelloUri
import app.airnox.vault.transport.RendezvousUuid

/** The QR SESSION responder's answer to a HOST CARD: while it scans for the desktop's next frame, the desktop may
 * show its card instead (a Sync on this phone's record puts the card up, and its webcam waits for the hello before
 * KK msg1). */
class QrSessionCardAnswer(
    private val pinnedStaticPub: ByteArray,
    private val ownStaticPub: suspend () -> ByteArray?,
    private val deriveKnownTag: (token: ByteArray, ownStaticPub: ByteArray) -> String =
        { token, own -> RendezvousUuid.forPeer(token, own) },
    // The pair-me tag, for the forgotten-desktop offer ([pairMeHelloUri]). Evaluated only when defaulted.
    private val deriveUnpairedTag: (token: ByteArray) -> String = { token -> RendezvousUuid.unpaired(token) },
) {
    /** The hello to show, or null while there is nothing to answer. */
    var helloUri by mutableStateOf<String?>(null)
        private set

    /** Why the last card could not be answered (a seam failure), or null. Cleared by the next card. */
    var failure by mutableStateOf<UiMessage?>(null)
        private set

    /** WHICH card this machine last answered, as a key (hex of its token), or null before the first. Keyed by
     * CONTENT: every decode parses a fresh array, and a key compared by reference would restart whatever waits on
     * it at camera cadence — the forgotten-desktop wait ([HandshakeWait]) starts here. */
    var answeredCardKey by mutableStateOf<String?>(null)
        private set

    /** The token behind [answeredCardKey] — what a pair-again answer echoes. */
    private var answeredToken: ByteArray? = null

    /** Feed one decoded symbol text (the scanner's raw-text branch). Never throws on input. */
    suspend fun accept(text: String) {
        val card = HostCardUri.parse(text) ?: return
        if (!card.staticPub.contentEquals(pinnedStaticPub)) return // another desktop's card: not ours to answer
        if (HostCardUri.Transport.QR !in card.transports) {
            failure = BLE_ONLY_CARD // THIS desktop's card, but it listens on the air: a symbol answers nothing
            return
        }
        val own = try {
            ownStaticPub()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (t: Throwable) {
            failure = UiMessage.ofRefusal(t, IDENTITY_NOT_READY)
            return
        }
        if (own == null) {
            failure = IDENTITY_NOT_READY
            return
        }
        val uri = try {
            HostHelloUri.build(card.token, deriveKnownTag(card.token, own))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (t: Throwable) {
            failure = UiMessage.ofRefusal(t, R.string.scan_could_not_build_answer)
            return
        }
        failure = null
        helloUri = uri
        answeredToken = card.token.copyOf()
        answeredCardKey = card.token.joinToString("") { "%02x".format(it) }
    }

    /** The desktop has read the hello (or the user gave up on it): back to scanning for the desktop's frames.
     *  Nothing is remembered — see the class note on why a card that keeps decoding is answered again. */
    fun dismiss() {
        helloUri = null
    }

    /** The PAIR-ME answer to the card this machine last answered: the same token under the unknown-host tag, the
     * one hello a desktop that no longer holds this phone can place (it begins a pairing, and the pairing replaces
     * this phone's old record once the codes are confirmed). */
    fun pairMeHelloUri(): String? {
        val token = answeredToken ?: return null
        return try {
            HostHelloUri.build(token, deriveUnpairedTag(token))
        } catch (t: Throwable) {
            failure = UiMessage.ofRefusal(t, R.string.scan_could_not_build_answer)
            null
        }
    }

    companion object {
        val IDENTITY_NOT_READY: UiMessage = UiMessage.of(R.string.session_card_identity_not_ready)
        val BLE_ONLY_CARD: UiMessage = UiMessage.of(R.string.session_card_ble_only)
    }
}
