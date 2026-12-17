package app.airnox.vault.ui.session

import android.app.NotificationManager
import android.media.AudioManager
import app.airnox.vault.NfcHeld
import app.airnox.vault.device.NfcEndpoint
import app.airnox.vault.device.SigningSeam
import app.airnox.vault.device.VerifySeam
import app.airnox.vault.diag.LogcatSteps
import app.airnox.vault.diag.RecordingSteps
import app.airnox.vault.journal.RecordingJournalSink
import app.airnox.vault.nfcHeldOf
import app.airnox.vault.transport.SapSession
import app.airnox.vault.ui.notify.AttentionCue
import app.airnox.vault.ui.notify.AttentionCues
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The person's side of what an NFC session holds: which endpoint's request is shown, and how an answer goes out. */
class NfcHeldRequestsTest {

    /** A session endpoint whose seams hold what the test sets, and record what reached them. */
    private class FakeSession : NfcEndpoint, SigningSeam, VerifySeam {
        var sign: SapSession.PendingSignature? = null
        var look: SapSession.PendingVerify? = null
        var closed = false
        var signThrows = false
        var lookThrows = false
        val approved = mutableListOf<Long>()
        val rejected = mutableListOf<Pair<Long, SapSession.RejectReason>>()
        val acknowledged = mutableListOf<Long>()
        val abandonedVerify = mutableListOf<SapSession.FailReason>()

        override val signing: SigningSeam get() = this
        override val journal = SessionJournal(null, { RecordingJournalSink() })
        override val verifying: VerifySeam get() = this
        override fun deliverInbound(frame: ByteArray) = Unit
        override fun pump(): Int = 0
        override fun takeOutbound(): ByteArray? = null
        override fun refuseHeld(): Boolean = false
        override fun isSpent(): Boolean = closed
        override fun release() = Unit

        override fun pendingSignature(): SapSession.PendingSignature? {
            check(!closed) { "session is closed" }
            check(!signThrows) { "unreadable" }
            return sign
        }
        override fun broadcastReceipt(): SapSession.BroadcastReceipt? = null
        override fun withdrawnToken(): Long = 0L
        override fun approve(token: Long): SapSession.ApproveOutcome {
            check(!closed) { "session is closed" }
            approved += token
            sign = null
            return SapSession.ApproveOutcome.SIGNED
        }
        override fun reject(token: Long, reason: SapSession.RejectReason): Boolean {
            check(!closed) { "session is closed" }
            rejected += token to reason
            sign = null
            return true
        }
        override fun abandonPending(reason: SapSession.FailReason): Boolean = (sign != null).also { sign = null }

        override fun pendingVerify(): SapSession.PendingVerify? {
            check(!closed) { "session is closed" }
            check(!lookThrows) { "unreadable" }
            return look
        }
        override fun acknowledgeVerify(token: Long): Boolean {
            acknowledged += token
            look = null
            return true
        }
        override fun abandonPendingVerify(reason: SapSession.FailReason): Boolean {
            abandonedVerify += reason
            return (look != null).also { look = null }
        }
    }

    /** A pairing: no seams. */
    private class FakePairing : NfcEndpoint {
        override fun deliverInbound(frame: ByteArray) = Unit
        override fun pump(): Int = 0
        override fun takeOutbound(): ByteArray? = null
        override fun refuseHeld(): Boolean = false
        override fun isSpent(): Boolean = false
        override fun release() = Unit
    }

    private val posted = ArrayDeque<() -> Unit>()
    private var flushes = 0
    private var postRefused = false
    private val cues = mutableListOf<Boolean>()
    private val log = RecordingSteps()
    private val held = NfcHeldRequests(
        post = { if (postRefused) false else { posted.addLast(it); true } },
        flush = { flushes++ },
        log = log,
        nowMs = { 1_000L },
        signCue = { vibrate -> cues += vibrate },
    )

    private fun drive() {
        while (posted.isNotEmpty()) posted.removeFirst()()
    }

    private fun signature(token: Long) = SapSession.PendingSignature(
        token, 1, "73c5da0a03d2d080",
        arrayOf("urn:mhda:nt:evm:ci:1:dt:bip44:dp:m/44'/60'/0'/0/0:wi:73c5da0a03d2d080"),
        arrayOf("nt:evm:ci:1"), arrayOf(ByteArray(32)), arrayOf("evm-keccak256"), "", ByteArray(0),
        arrayOf(
            SapSession.ScreenedOperation(
                derivationCode = 0, kindCode = 0, counterparty = "", recipient = "", spender = "", amount = "",
                amountUnitCode = 0, nativeValue = "", gasLimit = 0L,
                findingCodes = IntArray(0), findingSeverities = IntArray(0), findingSubjects = emptyArray(),
            ),
        ),
    )

    private fun address(token: Long) = SapSession.PendingVerify(
        token, 7,
        "urn:mhda:nt:evm:ci:1:dt:bip44:dp:m/44'/60'/0'/0/0:wi:73c5da0a03d2d080",
        "0xABCDEF", "73c5da0a03d2d080", "nt:evm:ci:1",
    )

    @Test
    fun `the host reads what is held as the facts its screen choice uses`() {
        assertEquals(NfcHeld(), nfcHeldOf(held))
        val session = FakeSession().apply { sign = signature(5); look = address(6) }
        held.turn(session)
        assertEquals(NfcHeld(signToken = 5L, verifyToken = 6L), nfcHeldOf(held))
        held.approve(5)
        drive()
        assertEquals("the decision's notice", NfcHeld(verifyToken = 6L, notice = true), nfcHeldOf(held))
        held.dismissNotices()
        drive()
        assertEquals(NfcHeld(verifyToken = 6L), nfcHeldOf(held))
        held.acknowledgeVerify(6)
        drive()
        assertEquals("the look's notice", NfcHeld(notice = true), nfcHeldOf(held))
        held.dismissNotices()
        drive()
        session.signThrows = true
        held.turn(session)
        assertEquals(NfcHeld(signFault = true), nfcHeldOf(held))
        session.signThrows = false
        session.lookThrows = true
        held.turn(session)
        assertEquals(NfcHeld(verifyFault = true), nfcHeldOf(held))
    }

    @Test
    fun `a session's held signature and address are shown, and a pairing is left to be refused`() {
        assertFalse(held.turn(FakePairing()))
        assertNull(held.confirm)
        val session = FakeSession().apply { sign = signature(5); look = address(6) }
        assertTrue(held.turn(session))
        assertEquals(5L, held.confirm?.request?.token)
        assertEquals(6L, held.verify?.request?.token)
    }

    @Test
    fun `a held signature is cued once, without vibration, so the phone stays on the reader`() {
        val session = FakeSession().apply { sign = signature(5) }
        held.turn(session)
        held.turn(session)
        assertEquals("one cue, told not to vibrate", listOf(false), cues)
    }

    @Test
    fun `the default cue, through the process-wide one, sounds and does not vibrate`() {
        val sounded = CountDownLatch(1)
        val vibrations = CopyOnWriteArrayList<Long>()
        AttentionCues.replace(
            AttentionCue(object : AttentionCue.Device {
                override fun ringerMode() = AudioManager.RINGER_MODE_NORMAL
                override fun interruptionFilter() = NotificationManager.INTERRUPTION_FILTER_ALL
                override fun inForeground() = true
                override fun canPostNotifications() = true
                override fun requestsChannelMuted() = false
                override fun vibrate(millis: Long) {
                    vibrations += millis
                }
                override fun playNotificationSound() = sounded.countDown()
            }),
        )
        try {
            NfcHeldRequests(post = { it(); true }, flush = {}, log = {}, nowMs = { 1_000L })
                .turn(FakeSession().apply { sign = signature(5) })
            // The sound follows the vibration's turn on the cue's one thread, so once it played both are settled.
            assertTrue("the sound played", sounded.await(10, TimeUnit.SECONDS))
            assertEquals("no vibration", emptyList<Long>(), vibrations.toList())
        } finally {
            AttentionCues.replace(null)
        }
    }

    @Test
    fun `an approval reaches the seam on the drive thread, and only then is the link flushed`() {
        val session = FakeSession().apply { sign = signature(5) }
        held.turn(session)
        held.approve(5)
        assertTrue("nothing touches the seam off the drive thread", session.approved.isEmpty())
        assertEquals(0, flushes)
        drive()
        assertEquals(listOf(5L), session.approved)
        assertEquals(1, flushes)
        assertEquals(DeviceConfirmState.Decision.SIGNED, held.confirm?.decision)
        assertNull(held.confirm?.request)
    }

    @Test
    fun `a rejection, the window's end and a look each go out with their own word`() {
        val session = FakeSession().apply { sign = signature(5) }
        held.turn(session)
        held.reject(5)
        drive()
        session.sign = signature(9)
        held.turn(session)
        held.expire(9)
        drive()
        assertEquals(
            listOf(5L to SapSession.RejectReason.USER, 9L to SapSession.RejectReason.TIMED_OUT),
            session.rejected,
        )
        session.look = address(11)
        held.turn(session)
        held.acknowledgeVerify(11)
        drive()
        assertEquals(listOf(11L), session.acknowledged)
        session.look = address(12)
        held.turn(session)
        held.giveUpVerify(SapSession.FailReason.REJECTED_BY_USER)
        drive()
        assertEquals(listOf(SapSession.FailReason.REJECTED_BY_USER), session.abandonedVerify)
        assertEquals(4, flushes)
    }

    @Test
    fun `a released endpoint leaves its request as gone, and a late answer touches nothing`() {
        val session = FakeSession().apply { sign = signature(5) }
        held.turn(session)
        held.ended(FakeSession()) // not the one served: nothing changes
        assertEquals(5L, held.confirm?.request?.token)
        held.ended(session)
        session.closed = true
        assertEquals(DeviceConfirmState.Decision.SESSION_GONE, held.confirm?.decision)
        held.approve(5)
        drive()
        assertTrue(session.approved.isEmpty())
    }

    @Test
    fun `a new endpoint gets new states, and a dismissal clears the notices with no flush`() {
        val first = FakeSession().apply { sign = signature(5) }
        held.turn(first)
        held.approve(5)
        drive()
        val second = FakeSession().apply { look = address(3) }
        held.turn(second)
        assertNull("the next session starts with no decision", held.confirm?.decision)
        assertEquals(3L, held.verify?.request?.token)
        held.acknowledgeVerify(3)
        drive()
        assertEquals(DeviceVerifyState.Outcome.ACKNOWLEDGED, held.verify?.outcome)
        val before = flushes
        held.dismissNotices()
        drive()
        assertNull(held.verify?.outcome)
        assertEquals(before, flushes)
    }

    @Test
    fun `a drive thread that refuses the post drops the answer without throwing`() {
        val session = FakeSession().apply { sign = signature(5) }
        held.turn(session)
        postRefused = true
        held.approve(5)
        assertTrue(session.approved.isEmpty())
        assertEquals(0, flushes)
        assertEquals(listOf("the drive thread is gone; \"approve\" was dropped"), log.faults)
    }

    /** The warnings of [turns], each a turn of its session, through the app's own log: a repeat is written once. */
    private fun warningsOf(vararg turns: FakeSession.() -> Unit, newSession: Boolean): Int {
        val warnings = mutableListOf<String>()
        val logged = NfcHeldRequests(
            post = { it(); true }, flush = {}, log = LogcatSteps("test", {}, warnings::add), nowMs = { 1_000L }, signCue = {},
        )
        var session = FakeSession()
        for (turn in turns) {
            if (newSession) {
                logged.ended(session)
                session = FakeSession()
            }
            session.turn()
            repeat(2) { logged.turn(session) }
        }
        return warnings.size
    }

    @Test
    fun `a request that cannot be read is a warning in each session, not once for the process`() {
        assertEquals("a signature", 2, warningsOf({ signThrows = true }, { signThrows = true }, newSession = true))
        assertEquals("an address", 2, warningsOf({ lookThrows = true }, { lookThrows = true }, newSession = true))
    }

    @Test
    fun `a second request that cannot be read in one session is a warning of its own`() {
        assertEquals(
            "a signature", 2,
            warningsOf({ signThrows = true }, { signThrows = false }, { signThrows = true }, newSession = false),
        )
        assertEquals(
            "an address", 2,
            warningsOf({ lookThrows = true }, { lookThrows = false }, { lookThrows = true }, newSession = false),
        )
    }
}
