package app.airnox.vault.ui.session

import android.app.NotificationManager
import android.media.AudioManager
import app.airnox.vault.R
import app.airnox.vault.device.SigningSeam
import app.airnox.vault.diag.RecordingSteps
import app.airnox.vault.journal.DurableResult
import app.airnox.vault.journal.RecordingJournalSink
import app.airnox.vault.text.UiMessage
import app.airnox.vault.transport.SapSession
import app.airnox.vault.ui.notify.AttentionCue
import app.airnox.vault.ui.notify.AttentionCues
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Pure-JVM coverage for the human decision over a held signing request. */
class DeviceConfirmStateTest {

    /** A scriptable stand-in for the live session's signing seam. */
    private class FakeSeam : SigningSeam {
        var held: SapSession.PendingSignature? = null
        var approveOutcome = SapSession.ApproveOutcome.SIGNED
        var rejectAccepted = true
        var closed = false

        /** Thrown by [pendingSignature] only — the core's fail-loud on a shape this build cannot render. */
        var unreadable: Throwable? = null

        /** Thrown by [approve] — the core's fail-loud on an outcome this build has no name for. */
        var approveThrows: Throwable? = null

        val approved = mutableListOf<Long>()
        val rejected = mutableListOf<Long>()
        val reasons = mutableListOf<SapSession.RejectReason>()
        var abandonCalls = 0

        override fun pendingSignature(): SapSession.PendingSignature? {
            if (closed) throw IllegalStateException("session is closed")
            unreadable?.let { throw it }
            return held
        }

        override fun approve(token: Long): SapSession.ApproveOutcome {
            if (closed) throw IllegalStateException("session is closed")
            approveThrows?.let { throw it }
            approved += token
            if (approveOutcome == SapSession.ApproveOutcome.SIGNED) held = null
            return approveOutcome
        }

        override fun reject(token: Long, reason: SapSession.RejectReason): Boolean {
            if (closed) throw IllegalStateException("session is closed")
            rejected += token
            reasons += reason
            if (rejectAccepted) held = null
            return rejectAccepted
        }

        override fun abandonPending(reason: SapSession.FailReason): Boolean {
            abandonCalls++
            if (closed) throw IllegalStateException("session is closed")
            val had = held != null
            held = null
            return had
        }

        /** What the desktop has said about our signature. Already bound to OUR request by the real seam. */
        var receipt: SapSession.BroadcastReceipt? = null
        var receiptThrows: Throwable? = null
        var receiptReads = 0

        override fun broadcastReceipt(): SapSession.BroadcastReceipt? {
            receiptReads++
            receiptThrows?.let { throw it }
            return receipt
        }

        /** The token of the last held request the desktop withdrew, as the real session samples it. */
        var withdrawn = 0L

        override fun withdrawnToken(): Long = withdrawn
    }

    private fun pending(
        token: Long,
        wi: String = "73c5da0a03d2d080",
        chainKey: String = "nt:evm:ci:1",
        digest: Byte = 0,
        screening: Array<SapSession.ScreenedOperation> = arrayOf(notDerived()),
    ) = SapSession.PendingSignature(
        token, 1, wi,
        arrayOf("urn:mhda:$chainKey:dt:bip44:dp:m/44'/60'/0'/0/0:wi:$wi"),
        arrayOf(chainKey), arrayOf(ByteArray(32) { digest }), arrayOf("evm-keccak256"), "", ByteArray(0),
        screening,
    )

    /** Where the decisions are journaled; it accepts every write, so these cases see the decisions alone. */
    private val sink = RecordingJournalSink()

    private val log = RecordingSteps()
    private fun state(seam: SigningSeam) = DeviceConfirmState(seam, SessionJournal(null, { sink }), log = log)

    @Test
    fun aFailureToSignIsAFaultAndADecisionIsNot() {
        val seam = FakeSeam()
        val s = state(seam)
        fun answered(token: Long, act: DeviceConfirmState.() -> Unit): List<String> {
            seam.held = pending(token)
            s.refresh()
            s.act()
            return log.faults.toList().also { log.faults.clear() }
        }
        assertEquals(emptyList<String>(), answered(1) { approve(1) })
        assertEquals(emptyList<String>(), answered(2) { reject(2) })
        seam.approveOutcome = SapSession.ApproveOutcome.SIGN_FAILED
        assertEquals(listOf("decision: SIGN_FAILED"), answered(3) { approve(3) })
        seam.approveThrows = IllegalStateException("no name for wi 73c5da0a03d2d080")
        assertEquals(
            listOf("approve failed, session closed: false: IllegalStateException"), answered(4) { approve(4) },
        )
    }

    @Test
    fun aRequestThatCannotBeReadAndAnApprovalThatCannotBeRecordedAreFaults() {
        val unreadable = state(FakeSeam().apply { unreadable = IllegalStateException("a shape with no name") })
        repeat(2) { unreadable.refresh() }
        assertEquals(listOf("cannot read the pending request: IllegalStateException"), log.faults)

        log.faults.clear()
        val refused = DeviceConfirmState(FakeSeam().apply { held = pending(5) }, SessionJournal(null, { null }), log = log)
        refused.refresh()
        refused.approve(5)
        assertEquals(DeviceConfirmState.Decision.JOURNAL_REFUSED, refused.decision)
        assertEquals(listOf("decision: JOURNAL_REFUSED (FAULT)"), log.faults)
    }

    @Test
    fun nothingHeldMeansNothingToShow() {
        val s = state(FakeSeam())
        assertFalse(s.refresh())
        assertNull(s.request)
        assertNull(s.fault)
        assertFalse(s.needsUser)
    }

    @Test
    fun aHeldRequestIsProjectedForDisplay() {
        val s = state(FakeSeam().apply { held = pending(7) })
        assertTrue(s.refresh())
        assertEquals(7L, s.request!!.token)
        assertEquals("Ethereum", s.request!!.items[0].chainTitle)
        assertTrue(s.needsUser)
    }

    @Test
    fun aNewTokenReplacesTheProjectionWholesale() {
        // Never PATCH: a screen showing one request's wallet beside another's digest is exactly what the
        // atomic snapshot exists to prevent. The two snapshots differ in every field, so a refresh that
        // updated only the token would fail here rather than pass by coincidence.
        val seam = FakeSeam().apply { held = pending(1) }
        val s = state(seam)
        s.refresh()
        seam.held = pending(2, wi = "ffffffffffffffff", chainKey = "nt:tron:ci:mainnet", digest = 0xab.toByte())
        s.refresh()
        val shown = s.request!!
        assertEquals(2L, shown.token)
        assertEquals("ffffffffffffffff", shown.walletId)
        assertEquals("TRON", shown.items[0].chainTitle)
        assertEquals("ab".repeat(32), shown.items[0].digestHex)
    }

    @Test
    fun approvingRelaysTheTokenOfWhatWasShown() {
        val seam = FakeSeam().apply { held = pending(42) }
        val s = state(seam)
        s.refresh()
        s.approve(42L)
        assertEquals(listOf(42L), seam.approved)
        assertEquals(DeviceConfirmState.Decision.SIGNED, s.decision)
        assertNull("the screen must come down once resolved", s.request)
    }

    @Test
    fun aSecondTapCannotResolveTheNextRequest() {
        // THE reason a decision carries a token AND the state clears itself: a double tap, or a tap racing the
        // next request in, must not approve something the user never read.
        val seam = FakeSeam().apply { held = pending(1) }
        val s = state(seam)
        s.refresh()
        s.approve(1L)
        seam.held = pending(2) // the desktop's next request arrives
        s.approve(1L) // a stray second tap, carrying the token that WAS on screen
        assertEquals("only the request that was on screen was approved", listOf(1L), seam.approved)
    }

    @Test
    fun aDecisionForASupersededRequestIsIgnored() {
        // The swap-mid-gesture window: refresh replaces request A with B within one tick, and the finger
        // releases carrying A's token. It must resolve NOTHING rather than approve B.
        val seam = FakeSeam().apply { held = pending(1) }
        val s = state(seam)
        s.refresh()
        seam.held = pending(2)
        s.refresh()
        s.approve(1L)
        assertTrue("the superseded token approves nothing", seam.approved.isEmpty())
        assertNull("and no outcome is claimed", s.decision)
        s.approve(2L)
        assertEquals(listOf(2L), seam.approved)
    }

    @Test
    fun aStaleApprovalIsReportedAsLateAndNeverAsSigned() {
        val seam = FakeSeam().apply { held = pending(5); approveOutcome = SapSession.ApproveOutcome.STALE }
        val s = state(seam)
        s.refresh()
        s.approve(5L)
        assertEquals(DeviceConfirmState.Decision.LATE, s.decision)
    }

    @Test
    fun aFailedSignIsItsOwnOutcome() {
        val seam = FakeSeam().apply { held = pending(5); approveOutcome = SapSession.ApproveOutcome.SIGN_FAILED }
        val s = state(seam)
        s.refresh()
        s.approve(5L)
        assertEquals(DeviceConfirmState.Decision.SIGN_FAILED, s.decision)
    }

    @Test
    fun rejectingRelaysAUserRejectionAndReportsIt() {
        val seam = FakeSeam().apply { held = pending(9) }
        val s = state(seam)
        s.refresh()
        s.reject(9L)
        assertEquals(listOf(9L), seam.rejected)
        assertEquals(DeviceConfirmState.Decision.REJECTED, s.decision)
        assertNull(s.request)
    }

    @Test
    fun aRejectionTheSeamRefusedIsLateNotRejected() {
        // false from the seam means NOTHING was sent. Reporting "rejected" would claim a reply the desktop
        // never received.
        val seam = FakeSeam().apply { held = pending(9); rejectAccepted = false }
        val s = state(seam)
        s.refresh()
        s.reject(9L)
        assertEquals(DeviceConfirmState.Decision.LATE, s.decision)
    }

    @Test
    fun aClosedSessionIsReportedAsTheLinkGoingAwayNotAsALateDecision() {
        val seam = FakeSeam().apply { held = pending(3) }
        val s = state(seam)
        s.refresh()
        seam.closed = true // the link dropped while the confirm screen was up
        s.approve(3L)
        assertEquals(DeviceConfirmState.Decision.SESSION_GONE, s.decision)
        assertNull(s.request)
    }

    @Test
    fun aCoreFailLoudOnApproveIsItsOwnOutcomeAndNeverReportedAsLate() {
        // SapSession.approveSignature throws on an outcome code it does not recognise, precisely so a future
        // outcome is never rendered as something else. On a LIVE session that must not become "your decision
        // was late" — the device may have transmitted something, and only the fault name says so honestly.
        val seam = FakeSeam().apply {
            held = pending(4)
            approveThrows = IllegalStateException("unknown approve outcome 7")
        }
        val s = state(seam)
        s.refresh()
        s.approve(4L)
        assertEquals(DeviceConfirmState.Decision.DEVICE_FAULT, s.decision)
    }

    @Test
    fun anUnissuedTokenIsAFaultNotALateDecision() {
        val seam = FakeSeam().apply { held = pending(4); approveThrows = IllegalArgumentException("bad token") }
        val s = state(seam)
        s.refresh()
        s.approve(4L)
        assertEquals(DeviceConfirmState.Decision.DEVICE_FAULT, s.decision)
    }

    @Test
    fun aRequestThisBuildCannotReadRaisesAFaultRatherThanVanishing() {
        // SapSession.PendingSignature fails loud on an unknown KIND. Swallowing that as "nothing is held"
        // would leave the seam HOLDING the request: the screen never appears, the peer waits forever, and
        // every later request in the session answers ERROR(busy) — all invisibly.
        val seam = FakeSeam().apply { unreadable = IllegalStateException("unknown pending-signature kind 3") }
        val s = state(seam)
        assertTrue("the screen must still come up", s.refresh())
        assertNull(s.request)
        assertNotNull(s.fault)
        assertTrue(s.needsUser)
        // ...in our words: the core's English diagnostic goes to the log, not onto the screen.
        assertEquals(UiMessage.of(R.string.session_fault_unreadable_request), s.fault)
    }

    @Test
    fun aFaultClearsOnceTheSeamIsReadableAgain() {
        val seam = FakeSeam().apply { unreadable = IllegalStateException("transient") }
        val s = state(seam)
        s.refresh()
        assertNotNull(s.fault)
        seam.unreadable = null
        seam.held = pending(2)
        assertTrue(s.refresh())
        assertNull(s.fault)
        assertEquals(2L, s.request!!.token)
    }

    @Test
    fun theLinkGoingAwayRecordsThatNothingWasSent() {
        // Dropping the state instead would erase the notice the user is owed and make a decision landing a
        // moment later a silent no-op.
        val seam = FakeSeam().apply { held = pending(6) }
        val s = state(seam)
        s.refresh()
        s.linkLost()
        assertEquals(DeviceConfirmState.Decision.SESSION_GONE, s.decision)
        assertNull(s.request)
    }

    @Test
    fun theLinkGoingAwayWithNothingHeldClaimsNothing() {
        val s = state(FakeSeam())
        s.refresh()
        s.linkLost()
        assertNull("no request, no outcome to report", s.decision)
    }

    @Test
    fun aRecordedOutcomeSurvivesTheLinkGoingAway() {
        // The case the BLE screen exists for: sign, the desktop takes it and closes, and the user still has
        // to be able to read "Signed on this device".
        val seam = FakeSeam().apply { held = pending(8) }
        val s = state(seam)
        s.refresh()
        s.approve(8L)
        assertEquals(DeviceConfirmState.Decision.SIGNED, s.decision)
        s.linkLost()
        assertEquals("the outcome is not erased by the link ending", DeviceConfirmState.Decision.SIGNED, s.decision)
    }

    @Test
    fun exitingAbandonsWhatIsHeldSoThePeerIsNotLeftWaiting() {
        val seam = FakeSeam().apply { held = pending(4) }
        val s = state(seam)
        s.refresh()
        assertTrue(s.abandon())
        assertEquals(1, seam.abandonCalls)
        assertNull(s.request)
    }

    @Test
    fun exitingWithNothingHeldAbandonsNothing() {
        assertFalse(state(FakeSeam()).abandon())
    }

    @Test
    fun abandonOnAClosedSessionIsNotAnError() {
        val seam = FakeSeam().apply { held = pending(4); closed = true }
        assertFalse("a throw on the way out must not take the screen down with it", state(seam).abandon())
    }

    @Test
    fun aDecisionIsClearedOnceShown() {
        val seam = FakeSeam().apply { held = pending(1) }
        val s = state(seam)
        s.refresh()
        s.reject(1L)
        s.clearDecision()
        assertNull(s.decision)
    }

    // ---- The last leg: the desktop's word that what we signed reached the network -------------------------

    private fun receipt(hash: String = "0xdeadbeef") =
        SapSession.BroadcastReceipt(91L, "nt:evm:ci:11155111", hash)

    @Test
    fun aSignatureIsNotSentUntilTheDesktopSaysSo() {
        val seam = FakeSeam().apply { held = pending(1) }
        val s = state(seam)
        s.refresh()
        s.approve(1L)
        assertEquals(DeviceConfirmState.Decision.SIGNED, s.decision)
        // Nothing has been heard. Saying "sent" here would be this device inventing the one fact the whole
        // last leg exists to be TOLD — from here a broadcast signature and a discarded one look identical.
        assertNull(s.sent)
        s.refresh()
        assertNull(s.sent)
    }

    @Test
    fun theReceiptArrivesOnALaterTickAndIsShownBesideTheSignature() {
        val seam = FakeSeam().apply { held = pending(1) }
        val s = state(seam)
        s.refresh()
        s.approve(1L)
        // A receipt reaches a session where NOTHING is held any more — the normal state after a signature.
        // A poll placed after refresh()'s "nothing pending" return would never run on this path.
        seam.receipt = receipt()
        assertFalse("nothing is held, so the confirm screen stays down", s.refresh())
        assertEquals("0xdeadbeef", s.sent?.txHash)
        assertEquals(DeviceConfirmState.Decision.SIGNED, s.decision)
    }

    @Test
    fun theReceiptIsReadOnceAndNotRePolledEveryTick() {
        val seam = FakeSeam().apply { held = pending(1) }
        val s = state(seam)
        s.refresh()
        s.approve(1L)
        seam.receipt = receipt()
        s.refresh()
        val readsAfterFirst = seam.receiptReads
        repeat(5) { s.refresh() }
        assertEquals("a receipt is not consumed; re-reading only re-logs the same fact",
                     readsAfterFirst, seam.receiptReads)
    }

    @Test
    fun noReceiptIsReadWhileNothingOfOursIsOnTheNetwork() {
        val seam = FakeSeam().apply { held = pending(1); receipt = receipt() }
        val s = state(seam)
        s.refresh()
        s.reject(1L)
        // REJECTED: nothing of ours was broadcast, so any receipt readable now can only belong to an earlier
        // operation. It is not read at all, and certainly not shown.
        s.refresh()
        assertNull(s.sent)
        assertEquals(0, seam.receiptReads)
    }

    @Test
    fun aNewRequestDropsThePreviousTransactionsHash() {
        val seam = FakeSeam().apply { held = pending(1) }
        val s = state(seam)
        s.refresh()
        s.approve(1L)
        seam.receipt = receipt("0x1111")
        s.refresh()
        assertEquals("0x1111", s.sent?.txHash)

        // The desktop asks for a SECOND signature. The old hash must not still be on screen under it — a
        // user would read it as confirmation of the thing they are being asked to approve NOW.
        seam.held = pending(2)
        assertTrue(s.refresh())
        assertNull(s.sent)
        assertNull(s.decision)
    }

    @Test
    fun aSecondDecisionDropsTheHashThatBelongedToTheFirst() {
        val seam = FakeSeam().apply { held = pending(1) }
        val s = state(seam)
        s.refresh()
        s.approve(1L)
        seam.receipt = receipt("0x2222")
        s.refresh()
        assertEquals("0x2222", s.sent?.txHash)

        seam.held = pending(2)
        s.refresh()
        s.reject(2L)
        assertEquals(DeviceConfirmState.Decision.REJECTED, s.decision)
        assertNull("a rejection carries no transaction hash", s.sent)
    }

    @Test
    fun aReceiptThatCannotBeReadCostsTheSentLineAndNothingElse() {
        val seam = FakeSeam().apply { held = pending(1) }
        val s = state(seam)
        s.refresh()
        s.approve(1L)
        seam.receiptThrows = IllegalStateException("session is closed")
        s.refresh()
        assertNull(s.sent)
        assertEquals("the outcome the user already has must survive it",
                     DeviceConfirmState.Decision.SIGNED, s.decision)
    }

    @Test
    fun aDecisionIsDeliveredOnlyOnceTheFlushSaysSo() {
        val seam = FakeSeam().apply { held = pending(1) }
        val s = state(seam)
        s.refresh()
        s.approve(1L)
        // Until the transport answers, nothing on screen may say the desktop has the answer.
        assertNull(s.delivered)
        s.markDelivered(true)
        assertEquals(true, s.delivered)
    }

    @Test
    fun aDecisionSettlesItsDeliveryOnce() {
        val seam = FakeSeam().apply { held = pending(1) }
        val s = state(seam)
        s.refresh()
        s.reject(1L)
        s.markDelivered(true)
        // A later flush that failed says nothing of an answer that already left.
        s.markDelivered(false)
        assertEquals(true, s.delivered)
    }

    @Test
    fun aDeliveryBelongsToItsOwnDecisionAndIsNeverCarriedIntoTheNext() {
        val seam = FakeSeam().apply { held = pending(1) }
        val s = state(seam)
        s.refresh()
        s.approve(1L)
        s.markDelivered(true)

        // A second request clears the first decision, and its delivery with it.
        seam.held = pending(2)
        assertTrue(s.refresh())
        assertNull(s.delivered)
        // With no decision standing there is nothing whose delivery could be recorded.
        s.markDelivered(true)
        assertNull(s.delivered)

        s.reject(2L)
        assertEquals(DeviceConfirmState.Decision.REJECTED, s.decision)
        assertNull("the first answer's delivery is not this decline's", s.delivered)
        s.markDelivered(false)
        assertEquals(false, s.delivered)

        // The desktop withdraws a third request: a decision recorded with no flush says nothing of delivery.
        seam.held = pending(3)
        s.refresh()
        s.markDelivered(true)
        seam.withdrawn = 3L
        seam.held = null
        s.refresh()
        assertEquals(DeviceConfirmState.Decision.WITHDRAWN, s.decision)
        assertNull(s.delivered)

        s.markDelivered(true)
        s.clearDecision()
        assertNull(s.delivered)
    }

    /** A screening entry for a family this build cannot decode — the honest default for a fixture that is not
     * about the screening. */
    private fun notDerived() = SapSession.ScreenedOperation(
        derivationCode = 0, kindCode = 0, counterparty = "", recipient = "", spender = "", amount = "",
        amountUnitCode = 0, nativeValue = "", gasLimit = 0L,
        findingCodes = IntArray(0), findingSeverities = IntArray(0), findingSubjects = emptyArray(),
    )

    // ---- A request a system rule blocked is declined as the rule's refusal ----

    @Test
    fun aBlockedRequestIsDeclinedAsThePolicysRefusal() {
        val seam = FakeSeam()
        seam.held = SapSession.PendingSignature(
            7L, 1, "73c5da0a03d2d080", arrayOf("urn:mhda:nt:evm:ci:1:dt:bip44:dp:m/44'/60'/0'/0/0:wi:73c5da0a03d2d080"),
            arrayOf("nt:evm:ci:1"), arrayOf(ByteArray(32)), arrayOf("evm-keccak256"), "", ByteArray(0),
            arrayOf(notDerived()), SapSession.ScreenedTransaction.EMPTY,
            policyBlocked = true, policyRefusal = "The rule's sentence.",
            policyCodes = intArrayOf(11), policySeverities = intArrayOf(3), policySubjects = arrayOf("0x0"),
        )
        val s = state(seam)
        assertTrue(s.refresh())
        s.reject(7L)
        assertEquals(listOf(SapSession.RejectReason.POLICY), seam.reasons)
    }

    @Test
    fun anOrdinaryDeclineIsTheUsers() {
        val seam = FakeSeam()
        seam.held = pending(8L)
        val s = state(seam)
        assertTrue(s.refresh())
        s.reject(8L)
        assertEquals(listOf(SapSession.RejectReason.USER), seam.reasons)
    }

    // ---- The screen's own window is not the person's Decline ----

    @Test
    fun theWindowRunningOutIsSentAsTimedOutNotAsTheUsersDecline() {
        val seam = FakeSeam()
        seam.held = pending(8L)
        val s = state(seam)
        assertTrue(s.refresh())
        s.expire(8L)
        assertEquals(listOf(SapSession.RejectReason.TIMED_OUT), seam.reasons)
        assertEquals(DeviceConfirmState.Decision.TIMED_OUT, s.decision)
        assertNull(s.request)
    }

    @Test
    fun aBlockedRequestWhoseWindowRunsOutIsStillTheFiltersRefusal() {
        // The filter's block is why it cannot be signed, whoever did not answer: the desktop says the rule.
        val seam = FakeSeam()
        seam.held = SapSession.PendingSignature(
            7L, 1, "73c5da0a03d2d080", arrayOf("urn:mhda:nt:evm:ci:1:dt:bip44:dp:m/44'/60'/0'/0/0:wi:73c5da0a03d2d080"),
            arrayOf("nt:evm:ci:1"), arrayOf(ByteArray(32)), arrayOf("evm-keccak256"), "", ByteArray(0),
            arrayOf(notDerived()), SapSession.ScreenedTransaction.EMPTY,
            policyBlocked = true, policyRefusal = "The rule's sentence.",
            policyCodes = intArrayOf(11), policySeverities = intArrayOf(3), policySubjects = arrayOf("0x0"),
        )
        val s = state(seam)
        assertTrue(s.refresh())
        s.expire(7L)
        assertEquals(listOf(SapSession.RejectReason.POLICY), seam.reasons)
        assertEquals(DeviceConfirmState.Decision.REJECTED, s.decision)
    }

    @Test
    fun aWindowThatRunsOutOnAStaleTokenIsLate() {
        val seam = FakeSeam().apply { held = pending(9); rejectAccepted = false }
        val s = state(seam)
        assertTrue(s.refresh())
        s.expire(9L)
        assertEquals(listOf(SapSession.RejectReason.TIMED_OUT), seam.reasons)
        assertEquals(DeviceConfirmState.Decision.LATE, s.decision)
    }

    @Test
    fun aWindowForARequestNoLongerOnScreenSendsNothing() {
        val seam = FakeSeam().apply { held = pending(9) }
        val s = state(seam)
        assertTrue(s.refresh())
        s.expire(8L)
        assertTrue(seam.rejected.isEmpty())
        assertNull(s.decision)
    }

    // ---- A request the desktop withdrew is said so, not closed without a word ----

    @Test
    fun aRequestTheDesktopWithdrewIsSaidSo() {
        // The held request vanishes and the seam names it as withdrawn.
        val seam = FakeSeam()
        val s = state(seam)
        seam.held = pending(5L)
        assertTrue(s.refresh())
        seam.held = null
        seam.withdrawn = 5L
        assertFalse(s.refresh())
        assertEquals(DeviceConfirmState.Decision.WITHDRAWN, s.decision)
        assertNull(s.request)
    }

    @Test
    fun aRequestThatVanishedWithoutAWithdrawalSaysNothing() {
        // Resolved elsewhere or swept by the app lock: no withdrawal named it, so no decision is invented.
        val seam = FakeSeam()
        val s = state(seam)
        seam.held = pending(5L)
        assertTrue(s.refresh())
        seam.held = null
        assertFalse(s.refresh())
        assertNull(s.decision)
    }

    @Test
    fun anOlderWithdrawalDoesNotNameTheRequestThatVanished() {
        // The last withdrawal was of an earlier request (token 4); request 5 vanished otherwise.
        val seam = FakeSeam()
        val s = state(seam)
        seam.withdrawn = 4L
        seam.held = pending(5L)
        assertTrue(s.refresh())
        seam.held = null
        assertFalse(s.refresh())
        assertNull(s.decision)
    }

    // THE ARRIVAL CUE: once per held request's token, whatever the screen shows in between.

    private var cues = 0

    private fun cued(seam: SigningSeam) =
        DeviceConfirmState(seam, SessionJournal(null, { sink }), log = {}, onArrived = { cues++ })

    @Test
    fun theDefaultArrivalCueVibratesAndSoundsThroughTheProcessWideCue() {
        // The default the QR and Bluetooth controllers leave in place; it runs on the process-wide cue's thread.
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
            DeviceConfirmState(FakeSeam().apply { held = pending(3) }, SessionJournal(null, { sink }), log = {})
                .refresh()
            assertTrue("the cue ran on its thread", sounded.await(10, TimeUnit.SECONDS))
            assertEquals(listOf(AttentionCue.SIGN_REQUEST_VIBRATION_MS), vibrations.toList())
        } finally {
            AttentionCues.replace(null)
        }
    }

    @Test
    fun aHeldRequestCuesOnceHoweverOftenItIsReRead() {
        val seam = FakeSeam().apply { held = pending(3) }
        val s = cued(seam)
        repeat(4) { assertTrue(s.refresh()) }
        assertEquals(1, cues)
    }

    @Test
    fun eachNewRequestCuesAgain() {
        val seam = FakeSeam().apply { held = pending(3) }
        val s = cued(seam)
        s.refresh()
        seam.held = pending(4)
        s.refresh()
        assertEquals(2, cues)
    }

    @Test
    fun aWithdrawnRequestDoesNotCueAgain() {
        val seam = FakeSeam().apply { held = pending(5) }
        val s = cued(seam)
        s.refresh()
        seam.held = null
        seam.withdrawn = 5L
        s.refresh()
        s.refresh()
        assertEquals(DeviceConfirmState.Decision.WITHDRAWN, s.decision)
        assertEquals(1, cues)
    }

    @Test
    fun aTransientReadFaultDoesNotCueTheSameRequestTwice() {
        val seam = FakeSeam().apply { held = pending(6) }
        val s = cued(seam)
        s.refresh()
        seam.unreadable = IllegalStateException("transient")
        s.refresh()
        seam.unreadable = null
        s.refresh()
        assertEquals(6L, s.request!!.token)
        assertEquals(1, cues)
    }

    @Test
    fun aRequestWhoseFirstReadFailsBrieflyIsCuedOnce() {
        val seam = FakeSeam().apply { unreadable = IllegalStateException("transient") }
        val s = cued(seam)
        s.refresh()
        seam.unreadable = null
        seam.held = pending(9)
        s.refresh()
        s.refresh()
        assertEquals(9L, s.request!!.token)
        assertEquals(1, cues)
    }

    @Test
    fun aRequestAfterAnAbandonedUnreadableOneIsCued() {
        val seam = FakeSeam().apply { unreadable = IllegalStateException("unknown pending-signature kind 3") }
        val s = cued(seam)
        s.refresh()
        s.abandon()
        seam.unreadable = null
        seam.held = pending(10)
        s.refresh()
        assertEquals(2, cues)
    }

    @Test
    fun anUnreadableRequestCuesOnceForItsWholeFault() {
        val seam = FakeSeam().apply { unreadable = IllegalStateException("unknown pending-signature kind 3") }
        val s = cued(seam)
        repeat(3) { assertTrue(s.refresh()) }
        assertEquals(1, cues)
    }

    // ── What the notice names: [DeviceConfirmState.decided] is the request each outcome was about ──────────────

    @Test
    fun anApprovalNamesTheRequestItApproved() {
        val seam = FakeSeam().apply { held = pending(7) }
        val s = state(seam)
        s.refresh()
        s.approve(7)
        assertEquals(DeviceConfirmState.Decision.SIGNED, s.decision)
        assertEquals(7L, s.decided?.token)
    }

    @Test
    fun aDeclineAndAnExpiryNameTheRequestTheyEnded() {
        val seam = FakeSeam().apply { held = pending(8) }
        val s = state(seam)
        s.refresh()
        s.reject(8)
        assertEquals(8L, s.decided?.token)
        seam.held = pending(9)
        s.refresh()
        s.expire(9)
        assertEquals(DeviceConfirmState.Decision.TIMED_OUT, s.decision)
        assertEquals(9L, s.decided?.token)
    }

    @Test
    fun aWithdrawalNamesTheRequestTheDesktopTookBack() {
        val seam = FakeSeam().apply { held = pending(5) }
        val s = state(seam)
        s.refresh()
        seam.held = null
        seam.withdrawn = 5L
        s.refresh()
        assertEquals(DeviceConfirmState.Decision.WITHDRAWN, s.decision)
        assertEquals(5L, s.decided?.token)
    }

    @Test
    fun theLinkGoingAwayNamesTheRequestItTookWithIt() {
        val seam = FakeSeam().apply { held = pending(6) }
        val s = state(seam)
        s.refresh()
        s.linkLost()
        assertEquals(6L, s.decided?.token)
    }

    @Test
    fun aRefusedJournalNamesTheRequestItRefused() {
        val seam = FakeSeam().apply { held = pending(4) }
        val s = state(seam)
        s.refresh()
        sink.refuse = DurableResult.Cause.STORAGE
        s.approve(4)
        assertEquals(DeviceConfirmState.Decision.JOURNAL_REFUSED, s.decision)
        assertEquals(4L, s.decided?.token)
    }

    @Test
    fun aNewRequestAndAClearedNoticeNameNothing() {
        // The next request's arrival clears the outcome and what it was about together: never one request's name
        // under another's outcome.
        val seam = FakeSeam().apply { held = pending(7) }
        val s = state(seam)
        s.refresh()
        s.approve(7)
        seam.held = pending(8)
        s.refresh()
        assertNull(s.decision)
        assertNull(s.decided)
        s.reject(8)
        assertEquals(8L, s.decided?.token)
        s.clearDecision()
        assertNull(s.decided)
    }
}
