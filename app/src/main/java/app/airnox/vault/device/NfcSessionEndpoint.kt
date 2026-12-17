package app.airnox.vault.device

import app.airnox.vault.journal.JournalOutcome
import app.airnox.vault.transport.SapSession
import app.airnox.vault.ui.session.SessionJournal
import kotlinx.coroutines.runBlocking

/** A session the slot opened for an NFC link, as [NfcLinkHolder] drives it: frames through the [driver], every
 * pump through [sessions] (serialized, the replay floor persisted), and the driver's seams for a person's answer.
 * It owns no thread: the holder calls it on the drive thread only. */
internal class NfcSessionEndpoint(
    private val driver: SapSessionDriver,
    private val sessions: SapSessionManager,
    private val release: (SapSessionDriver) -> Unit,
    private val onServed: () -> Unit = {},
) : NfcEndpoint {
    override val slotOwner: Any get() = driver
    override val signing: SigningSeam get() = driver
    override val verifying: VerifySeam get() = driver
    override val journal: SessionJournal get() = driver.journal

    override fun deliverInbound(frame: ByteArray) = driver.deliverInbound(frame)

    override fun pump(): Int = runBlocking { sessions.pump(driver) }.also { if (it > 0) onServed() }

    override fun takeOutbound(): ByteArray? = driver.takeOutbound()

    override fun refuseHeld(): Boolean {
        driver.journal.heldEnded(driver, driver, JournalOutcome.ABANDONED)
        val signature = driver.abandonPending(SapSession.FailReason.BUSY)
        return signature or driver.abandonPendingVerify(SapSession.FailReason.BUSY)
    }

    override fun holdsQuestion(): Boolean = driver.pendingSignature() != null || driver.pendingVerify() != null

    override fun isSpent(): Boolean = driver.phase().isTerminal()

    override fun failed(): Boolean = driver.phase() == SapSession.Phase.FAILED

    override fun refusedPairing(): Boolean = driver.handshakeRefused()

    override fun release() = release(driver)
}
