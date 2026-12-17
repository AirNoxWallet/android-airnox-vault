package app.airnox.vault.device

import app.airnox.vault.transport.HostCardUri

/** Where the pairing flow arms the NFC card for a desktop whose code the phone scanned: [NfcResponderHolder] in
 * production, a fake in the JVM tests. The next OPEN from that desktop opens a pairing bound to the card, which
 * the phone confirms under its default name (the card stands for the code comparison). */
interface NfcPairingArming {
    fun arm(card: HostCardUri.HostCard, onTraffic: () -> Unit = {}, onEnd: (NfcPairingEnd) -> Unit)

    /** Answer no OPEN with a pairing any more; one in flight records nothing, unless its confirm already began,
     * which then ends as it ends and is still reported. */
    fun disarm()
}

/** How an NFC pairing ended: the handshake's [Outcome] (with the static it pinned, null unless it paired), or a [Fault]. */
sealed interface NfcPairingEnd {
    class Outcome(val outcome: SapPairingDriver.Outcome, val pinned: ByteArray?) : NfcPairingEnd

    /** The handshake or its confirm threw: nothing is known to be recorded, and the link ends. */
    class Fault(val error: Throwable) : NfcPairingEnd
}
