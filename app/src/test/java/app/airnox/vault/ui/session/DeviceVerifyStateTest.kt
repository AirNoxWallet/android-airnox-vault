package app.airnox.vault.ui.session

import app.airnox.vault.R
import app.airnox.vault.device.VerifySeam
import app.airnox.vault.diag.RecordingSteps
import app.airnox.vault.journal.RecordingJournalSink
import app.airnox.vault.text.ProtocolText
import app.airnox.vault.text.UiMessage
import app.airnox.vault.transport.SapSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The human look over a held address verification: a look that arrived too late is not reported as sent, a tap on
 * an unread address acknowledges nothing, and no exit leaves the desktop waiting. */
class DeviceVerifyStateTest {

    /** Accepts every write: these cases are about the outcomes, the journal's own cases are in the journal tests. */
    private val journal = SessionJournal(null, { RecordingJournalSink() })

    private class FakeSeam : VerifySeam {
        var held: SapSession.PendingVerify? = null
        var acknowledgeAccepted = true
        var closed = false
        var unreadable: Throwable? = null
        var acknowledgeThrows: Throwable? = null
        val acknowledged = mutableListOf<Long>()
        var abandonCalls = 0
        val abandonReasons = mutableListOf<SapSession.FailReason>()

        override fun pendingVerify(): SapSession.PendingVerify? {
            if (closed) throw IllegalStateException("session is closed")
            unreadable?.let { throw it }
            return held
        }

        override fun acknowledgeVerify(token: Long): Boolean {
            if (closed) throw IllegalStateException("session is closed")
            acknowledgeThrows?.let { throw it }
            acknowledged += token
            if (acknowledgeAccepted) held = null
            return acknowledgeAccepted
        }

        override fun abandonPendingVerify(reason: SapSession.FailReason): Boolean {
            abandonCalls++
            abandonReasons += reason
            if (closed) throw IllegalStateException("session is closed")
            unreadable?.let { throw it } // the driver reads the seam first: unreadable there is unreadable here
            val had = held != null
            held = null
            return had
        }
    }

    private fun pending(token: Long, reqId: Long = 7, address: String = "0xABCDEF") = SapSession.PendingVerify(
        token, reqId,
        "urn:mhda:nt:evm:ci:1:dt:bip44:dp:m/44'/60'/0'/0/0:wi:73c5da0a03d2d080",
        address, "73c5da0a03d2d080", "nt:evm:ci:1",
    )

    private fun tonPending(walletVersion: String) = SapSession.PendingVerify(
        5, 7,
        "urn:mhda:nt:ton:ci:mainnet:dt:slip10:dp:m/44'/607'/0'/0'/0':wi:73c5da0a03d2d080",
        "UQDxAUFadQXDd3EXGa3TLF_EF66gMc9h3_aZ0j0zXNoIYUCc", "73c5da0a03d2d080", "nt:ton:ci:mainnet",
        walletVersion = walletVersion,
    )

    @Test
    fun aVerificationNamesItsNetworkAsTheConfirmScreenDoes() {
        assertEquals("Ethereum", DeviceVerifyRequest.of(pending(1)).chainTitle)
        val unnamed = SapSession.PendingVerify(
            1, 7, "urn:mhda:nt:evm:ci:999999991:dt:bip44:dp:m/44'/60'/0'/0/0:wi:73c5da0a03d2d080",
            "0xABCDEF", "73c5da0a03d2d080", "nt:evm:ci:999999991",
        )
        assertEquals(ProtocolText.of("evm / 999999991"), DeviceVerifyRequest.of(unnamed).chainTitle)
    }

    /** The state's monotonic clock: the verify window counts from what it reads at adoption. */
    private var clock = 50_000L

    @Test
    fun aRequestIsStampedWhenItIsAdoptedAndNotWhenItIsReRead() {
        // A verification held behind a signature is drawn only once the signature is answered; its window is the
        // desktop's wait, so it counts from here, not from the first frame that shows it.
        val seam = FakeSeam().apply { held = pending(1) }
        val state = DeviceVerifyState(seam, journal, log = {}, nowMs = { clock })
        assertTrue(state.refresh())
        assertEquals("stamped at adoption", 50_000L, state.request?.adoptedAtMs)
        clock += 20_000L
        assertTrue(state.refresh())
        assertEquals("a re-read of the same request keeps its stamp", 50_000L, state.request?.adoptedAtMs)
        seam.held = pending(2)
        assertTrue(state.refresh())
        assertEquals("a new request is stamped afresh", 70_000L, state.request?.adoptedAtMs)
    }

    @Test
    fun nothingHeldMeansNoScreen() {
        val seam = FakeSeam()
        val state = DeviceVerifyState(seam, journal, log = {}, nowMs = { clock })
        assertFalse(state.refresh())
        assertNull(state.request)
        assertFalse(state.needsUser)
    }

    @Test
    fun aHeldAddressIsProjectedWithDeviceVerifiedFactsOnly() {
        val seam = FakeSeam().apply { held = pending(1) }
        val state = DeviceVerifyState(seam, journal, log = {}, nowMs = { clock })
        assertTrue(state.refresh())
        val r = state.request
        assertNotNull(r)
        assertEquals(1L, r!!.token)
        assertEquals("0xABCDEF", r.address)
        assertEquals("nt:evm:ci:1", r.chainKey)
        assertEquals("73c5da0a03d2d080", r.walletId)
        assertEquals("m/44'/60'/0'/0/0", r.derivationPath)
        assertEquals("bip44", r.derivationType)
        assertTrue(state.needsUser)
    }

    @Test
    fun theLookGoesBackAndTheScreenComesDown() {
        val seam = FakeSeam().apply { held = pending(1) }
        val state = DeviceVerifyState(seam, journal, log = {}, nowMs = { clock })
        state.refresh()
        state.acknowledge(1)
        assertEquals(listOf(1L), seam.acknowledged)
        assertEquals(DeviceVerifyState.Outcome.ACKNOWLEDGED, state.outcome)
        assertNull(state.request)
        assertFalse(state.refresh())
        state.clearOutcome()
        assertNull(state.outcome)
    }

    @Test
    fun aStaleTokenAcknowledgesNothing() {
        // The user's tap names the address they READ; a newer request must not inherit it.
        val seam = FakeSeam().apply { held = pending(1) }
        val state = DeviceVerifyState(seam, journal, log = {}, nowMs = { clock })
        state.refresh()
        seam.held = pending(2, address = "0x999999") // swapped under the screen
        state.refresh()
        state.acknowledge(1)
        assertTrue("nothing was relayed for the stale token", seam.acknowledged.isEmpty())
        assertNull(state.outcome)
        assertEquals(2L, state.request?.token)
    }

    @Test
    fun aLateLookIsReportedAsLateNeverAsSent() {
        val seam = FakeSeam().apply { held = pending(1); acknowledgeAccepted = false }
        val state = DeviceVerifyState(seam, journal, log = {}, nowMs = { clock })
        state.refresh()
        state.acknowledge(1)
        assertEquals(DeviceVerifyState.Outcome.LATE, state.outcome)
        assertNull(state.request)
    }

    @Test
    fun aClosedSessionUnderTheTapIsSessionGoneAndAFaultIsDeviceFault() {
        val log = RecordingSteps()
        val closing = FakeSeam().apply { held = pending(1) }
        val s1 = DeviceVerifyState(closing, journal, log = log, nowMs = { clock })
        s1.refresh()
        closing.closed = true
        s1.acknowledge(1)
        assertEquals(DeviceVerifyState.Outcome.SESSION_GONE, s1.outcome)

        val faulty = FakeSeam().apply { held = pending(1); acknowledgeThrows = IllegalArgumentException("never issued") }
        val s2 = DeviceVerifyState(faulty, journal, log = log, nowMs = { clock })
        s2.refresh()
        s2.acknowledge(1)
        assertEquals(DeviceVerifyState.Outcome.DEVICE_FAULT, s2.outcome)
        assertEquals(
            listOf(
                "acknowledge failed, session closed: true: IllegalStateException",
                "acknowledge failed, session closed: false: IllegalArgumentException",
            ),
            log.faults,
        )
    }

    @Test
    fun anUnreadableSeamIsAFaultScreenNotSilence() {
        val seam = FakeSeam().apply { unreadable = IllegalStateException("cannot decode") }
        val log = RecordingSteps()
        val state = DeviceVerifyState(seam, journal, log = log, nowMs = { clock })
        assertTrue(state.refresh())
        assertEquals(listOf("cannot read the held verification: IllegalStateException"), log.faults)
        assertNull(state.request)
        // A diagnostic: our words for what could not be shown, not its English log line.
        assertEquals(UiMessage.of(R.string.session_fault_unreadable_verify), state.fault)
        assertTrue(state.needsUser)
        // Giving up on a seam that cannot be read sends NOTHING (the driver's abandon reads it first) — but the
        // screen still comes down: the fault is cleared, and the honest return value says nothing left.
        assertFalse(state.abandon(SapSession.FailReason.BUSY))
        assertNull(state.fault)
        assertEquals(1, seam.abandonCalls)
        // The link going away clears a fault too.
        seam.unreadable = IllegalStateException("cannot decode")
        assertTrue(state.refresh())
        state.linkLost()
        assertNull(state.fault)
        assertNull("nothing was held, so no outcome is owed", state.outcome)
    }

    @Test
    fun aNewAddressReplacesTheOutcomeOfTheLastOne() {
        val seam = FakeSeam().apply { held = pending(1) }
        val state = DeviceVerifyState(seam, journal, log = {}, nowMs = { clock })
        state.refresh()
        state.acknowledge(1)
        assertEquals(DeviceVerifyState.Outcome.ACKNOWLEDGED, state.outcome)
        seam.held = pending(2)
        assertTrue(state.refresh())
        assertNull("a new request on screen must not carry the previous one's notice", state.outcome)
        assertEquals(2L, state.request?.token)
    }

    @Test
    fun theLinkGoingAwayRecordsSessionGoneOnlyWhenSomethingWasHeld() {
        val seam = FakeSeam().apply { held = pending(1) }
        val state = DeviceVerifyState(seam, journal, log = {}, nowMs = { clock })
        state.refresh()
        state.linkLost()
        assertEquals(DeviceVerifyState.Outcome.SESSION_GONE, state.outcome)
        assertNull(state.request)

        val idle = DeviceVerifyState(FakeSeam(), journal, log = {}, nowMs = { clock })
        idle.linkLost()
        assertNull(idle.outcome)
    }

    @Test
    fun abandonIsHonestAboutWhetherAnythingLeft() {
        val seam = FakeSeam().apply { held = pending(1) }
        val state = DeviceVerifyState(seam, journal, log = {}, nowMs = { clock })
        state.refresh()
        assertTrue(state.abandon(SapSession.FailReason.BUSY))
        assertNull(state.request)
        assertFalse("nothing held, nothing owed", state.abandon(SapSession.FailReason.BUSY))
        seam.closed = true
        assertFalse("a closed session cannot be told anything", state.abandon(SapSession.FailReason.BUSY))
    }

    /** Cancel and Back tell the desktop the user declined to compare (rejected_by_user, 9), and
     * the screen's own window running out tells it timed_out (16). */
    @Test
    fun cancelAndBackSayTheUserDeclinedAndTheWindowSaysTimedOut() {
        val expected = mapOf(
            VerifyExit.CANCEL to SapSession.FailReason.REJECTED_BY_USER,
            VerifyExit.BACK to SapSession.FailReason.REJECTED_BY_USER,
            VerifyExit.DEADLINE to SapSession.FailReason.TIMED_OUT,
        )
        assertEquals("every way off the screen is named", VerifyExit.entries.toSet(), expected.keys)
        for ((exit, reason) in expected) {
            val seam = FakeSeam().apply { held = pending(1) }
            val state = DeviceVerifyState(seam, journal, log = {}, nowMs = { clock })
            state.refresh()
            assertTrue("$exit abandons what is held", state.abandon(exit.reason))
            assertEquals("$exit tells the desktop ${reason.name}", listOf(reason), seam.abandonReasons)
            assertNull(state.request)
        }
    }

    @Test
    fun noExitOfTheScreenSaysBusyAndTheCodesAreTheCatalogs() {
        // The protocol's error codes: rejected_by_user = 9, wallet_locked = 11, busy = 14, timed_out = 16.
        assertEquals(9, SapSession.FailReason.REJECTED_BY_USER.code)
        assertEquals(11, SapSession.FailReason.WALLET_LOCKED.code)
        assertEquals(14, SapSession.FailReason.BUSY.code)
        assertEquals(16, SapSession.FailReason.TIMED_OUT.code)
        assertEquals(9, VerifyExit.CANCEL.reason.code)
        assertEquals(9, VerifyExit.BACK.reason.code)
        assertEquals(16, VerifyExit.DEADLINE.reason.code)
        for (exit in VerifyExit.entries) {
            assertTrue("$exit must not say busy", exit.reason != SapSession.FailReason.BUSY)
        }
    }

    @Test
    fun everythingElseThatTakesTheScreenAwayStillSaysBusy() {
        // The teardown callers (a controller closing, a spent endpoint, the fault screen over a seam this device
        // cannot read) pass busy; the state hands the seam exactly what it was given, nothing of its own.
        val seam = FakeSeam().apply { held = pending(1) }
        val state = DeviceVerifyState(seam, journal, log = {}, nowMs = { clock })
        state.refresh()
        assertTrue(state.abandon(SapSession.FailReason.BUSY))
        assertEquals(listOf(SapSession.FailReason.BUSY), seam.abandonReasons)
    }

    @Test
    fun aTonVerifyCarriesTheContractItsAddressWasDerivedUnder() {
        val seam = FakeSeam().apply { held = tonPending("v4r2") }
        val state = DeviceVerifyState(seam, journal, log = {}, nowMs = { clock })
        assertTrue(state.refresh())
        assertEquals("v4r2", state.request!!.walletVersion)
        assertEquals("V4R2", state.request!!.contractLabel)

        val plain = DeviceVerifyRequest.of(pending(1))
        assertEquals("a request that names no contract shows none", "", plain.walletVersion)
        assertEquals("", plain.contractLabel)
    }
}
