package app.airnox.vault.device

import app.airnox.vault.transport.HostCardUri
import app.airnox.vault.transport.SapPairingSession
import kotlinx.coroutines.runBlocking

/** Whether an OPEN gets the armed pairing: its request holds the pairing slot of [armed], the card the phone
 * scanned, under the challenge the card resolved that OPEN under (a SELECT since then drew another). */
internal fun pairingAnswers(open: NfcOpen, armed: HostCardUri.HostCard?, card: NfcCardPort): Boolean =
    armed != null && card.requestNames(open.request, open.challenge, armed.token, armed.staticPub)

/** One NFC link's pairing: frames to and from the handshake, and the confirmation the scanned card stands for. One
 * that fails before it sent anything refuses like a session or a decoy would. */
internal class NfcPairingEndpoint(
    private val handshake: PairingHandshake,
    private val deliver: (ByteArray) -> Unit,
    private val take: () -> ByteArray?,
    private val giveBack: () -> Unit,
    private val takeConfirm: () -> Boolean,
    private val onSettled: (NfcPairingEnd) -> Unit,
) : NfcEndpoint {
    private var settled = false
    private var sent = false
    private var failedSilent = false

    override val slotOwner: Any get() = handshake

    override fun deliverInbound(frame: ByteArray) = settlingOnFault { deliver(frame) }

    override fun pump(): Int = settlingOnFault { handshake.pump().also { if (!settled) settle() } }

    override fun takeOutbound(): ByteArray? = take()?.also { sent = true }

    override fun refusedPairing(): Boolean = failedSilent

    override fun refuseHeld(): Boolean = false

    override fun isSpent(): Boolean = settled

    /** The slot's release closes the handshake. */
    override fun release() = giveBack()

    private fun <T> settlingOnFault(block: () -> T): T = try {
        block()
    } catch (t: Throwable) {
        if (!settled) {
            settled = true
            onSettled(NfcPairingEnd.Fault(t))
        }
        throw t
    }

    private fun settle() {
        val outcome = when (handshake.phase()) {
            SapPairingSession.Phase.AWAITING_USER_CONFIRM -> {
                if (!takeConfirm()) {
                    settled = true // the flow left: nothing is recorded, and nobody waits for an outcome
                    return
                }
                runBlocking { handshake.confirm(SessionParams.DEFAULT_PEER_NAME) }
            }
            SapPairingSession.Phase.FAILED -> handshake.failure()
            else -> null
        } ?: return
        settled = true
        failedSilent = outcome !is SapPairingDriver.Outcome.Paired && !sent
        val pinned = if (outcome is SapPairingDriver.Outcome.Paired) handshake.pinnedPeerStatic() else null
        onSettled(NfcPairingEnd.Outcome(outcome, pinned))
    }
}
