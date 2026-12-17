package app.airnox.vault.ui.pairing

import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import app.airnox.vault.R
import app.airnox.vault.crypto.SapFingerprint
import app.airnox.vault.device.StaticHex
import app.airnox.vault.transport.NativePeerStore
import app.airnox.vault.transport.SapPairingSession
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The pairing transports the app offers. Display only, and a different type from `SapPairingSession.Transport`:
 * that one is bound into the handshake, so a handshake begun over one link cannot be completed over another, and
 * it is recorded with the paired desktop. */
enum class PairingTransport(@StringRes val label: Int, @StringRes val detail: Int) {
    BLE(R.string.pairing_transport_ble, R.string.pairing_transport_ble_detail),
    QR(R.string.pairing_transport_qr, R.string.pairing_transport_qr_detail),
    LOOPBACK(R.string.pairing_transport_loopback, R.string.pairing_transport_loopback_detail),
    NFC(R.string.pairing_transport_nfc, R.string.pairing_transport_nfc_detail),
    ;

    companion object {
        /** The display transport for a recorded link. Total by construction: every core value has an entry,
         *  so a record can never be shown under a label that means a different link. */
        fun ofCore(transport: SapPairingSession.Transport): PairingTransport = when (transport) {
            SapPairingSession.Transport.BLE -> BLE
            SapPairingSession.Transport.QR -> QR
            SapPairingSession.Transport.LOOPBACK -> LOOPBACK
            SapPairingSession.Transport.NFC -> NFC
        }
    }
}

/** The durable roster record rendered as a [Peer]. Two private copies of this mapping would be two chances for one
 * screen to key a decision on the display fingerprint. */
fun uiPeer(record: NativePeerStore.Peer): Peer = Peer(
    staticPub = record.staticPub,
    id = SapFingerprint.of(record.staticPub), // display / index only
    name = record.name,
    transport = PairingTransport.ofCore(record.transport),
    boundWallets = record.boundWallets.toList(),
    proAllowed = record.proAllowed,
    lastSeen = record.lastSeen,
)

/** A wallet the device holds, offered when granting a peer access (ACL). */
data class WalletSummary(val id: String, val name: String, val seedModeLabel: String)

/** A paired desktop, read from the durable roster. [staticPub] is the record's identity; the fingerprint is
 * display only, never authorization. */
class Peer(
    staticPub: ByteArray,
    val id: String,
    val name: String,
    val transport: PairingTransport,
    val boundWallets: List<String>,
    val proAllowed: Boolean,
    val lastSeen: Long,
) {
    private val staticPubBytes: ByteArray = staticPub.copyOf()

    /** The record's identity, copied on the way in and on the way out. A shared array would let a holder
     *  mutate it AFTER the screen rendered this peer, so the revocation the user asked for would be keyed
     *  on bytes they never saw. */
    val staticPub: ByteArray get() = staticPubBytes.copyOf()

    /** VALUE equality, over the bytes and not the array identity: a re-read after a write rebuilds every
     *  peer, and reference equality would tell Compose that an unchanged row changed (and, worse, that a
     *  changed one had not). */
    override fun equals(other: Any?): Boolean =
        other is Peer &&
            staticPubBytes.contentEquals(other.staticPubBytes) &&
            id == other.id &&
            name == other.name &&
            transport == other.transport &&
            boundWallets == other.boundWallets &&
            proAllowed == other.proAllowed &&
            lastSeen == other.lastSeen

    override fun hashCode(): Int {
        var h = staticPubBytes.contentHashCode()
        h = 31 * h + id.hashCode()
        h = 31 * h + name.hashCode()
        h = 31 * h + transport.hashCode()
        h = 31 * h + boundWallets.hashCode()
        h = 31 * h + proAllowed.hashCode()
        h = 31 * h + lastSeen.hashCode()
        return h
    }
}

/** The label of a record's last session time, which comes from an untrusted clock: 0 means no session has run yet,
 * and a value beyond a representable date is not shown as one. */
fun lastSeenLabel(epochSeconds: Long): LastSeen = when {
    epochSeconds <= 0L -> LastSeen(R.string.pairing_no_session_yet)
    epochSeconds > MAX_DISPLAYABLE_EPOCH_SECONDS -> LastSeen(R.string.pairing_unreadable_clock)
    else -> LastSeen(
        R.string.pairing_last_seen,
        SimpleDateFormat(LAST_SEEN_FORMAT, Locale.US).format(Date(epochSeconds * 1000L)),
    )
}

/** The three things a `last_seen` can say, as the sentence to use and the date to put in it. The date itself is
 * deliberately still formatted here: `yyyy-MM-dd HH:mm` in [Locale.US] is a fixed, sortable spelling of an
 * UNTRUSTED clock, not a date a locale should restyle into something that reads as authoritative. */
data class LastSeen(@StringRes val text: Int, val formatted: String = "")

/** The spelling of a `last_seen`. Fixed and sortable on purpose: it describes a clock the record itself documents
 * as UNTRUSTED, and a locale-styled date would read as more authoritative than the value is. */
private const val LAST_SEEN_FORMAT = "yyyy-MM-dd HH:mm" // not translated: a date format, not a sentence

/** 9999-12-31T23:59:59Z — past this a `last_seen` is not a date this UI can render. */
private const val MAX_DISPLAYABLE_EPOCH_SECONDS = 253_402_300_799L

/** Days without contact after which the devices list marks a desktop and offers its Unpair. */
const val LONG_UNSEEN_DAYS = 30

private const val SECONDS_PER_DAY = 86_400L

/** The phone's wall clock in epoch seconds, the unit `last_seen` carries: what [isLongUnseen] is judged against. */
fun wallClockSeconds(): Long = System.currentTimeMillis() / 1000L

/** Whether a desktop last seen at [lastSeen] has gone more than [LONG_UNSEEN_DAYS] without contact, as of
 * [nowSeconds] (both epoch seconds). */
fun isLongUnseen(lastSeen: Long, nowSeconds: Long): Boolean =
    lastSeen > 0L && lastSeen <= MAX_DISPLAYABLE_EPOCH_SECONDS &&
        nowSeconds - lastSeen > LONG_UNSEEN_DAYS * SECONDS_PER_DAY

/** The caption a long-unseen row carries, counted with [LONG_UNSEEN_DAYS]; null when [isLongUnseen] is false. */
@PluralsRes
fun longUnseenCaption(lastSeen: Long, nowSeconds: Long): Int? =
    if (isLongUnseen(lastSeen, nowSeconds)) R.plurals.pairing_not_seen_for_days else null

sealed interface PairingStep {
    data object Peers : PairingStep

    /** There is no step to choose a transport: a pairing starts from the desktop's card. */
    data object BleAdvertise : PairingStep
    data object QrPairing : PairingStep
    data object SasCompare : PairingStep

    /** The NFC pairing: the desktop's code was scanned and the phone waits to be laid on its reader. The NFC card
     * answers that desktop's OPEN with a pairing bound to the scanned card, which needs no code comparison. */
    data object NfcTap : PairingStep

    /** The ACL grant that FOLLOWS a real pairing. */
    data class Grant(val staticHex: String) : PairingStep

    data object Success : PairingStep
    data class PeerDetail(val peerId: String) : PairingStep
}

/** Whether this step OWNS THE DEVICE'S SINGLE LINK, so the card-free responder stands down under it
 * ([app.airnox.vault.ui.session.ResponderArming]). */
fun PairingStep.ownsTheLink(): Boolean = when (this) {
    PairingStep.BleAdvertise, PairingStep.QrPairing, PairingStep.SasCompare -> true
    is PairingStep.Grant -> true
    // The NFC card IS the pairing's link: standing the responder down would turn it away (BACKGROUND) at the tap.
    PairingStep.NfcTap -> false
    PairingStep.Peers, PairingStep.Success -> false
    is PairingStep.PeerDetail -> false
}
