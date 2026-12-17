package app.airnox.vault.device

import app.airnox.vault.transport.SapPairingSession
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The NFC pairing endpoint over a scripted handshake: when it confirms, what it reports, and when it is spent. */
class NfcPairingEndpointTest {

    private class FakeHandshake : PairingHandshake {
        var phase = SapPairingSession.Phase.AWAITING_CONFIRM
        var failure: SapPairingDriver.Outcome? = null
        var failConfirm: Throwable? = null
        var failPump: Throwable? = null
        val confirmed = mutableListOf<String>()
        val pinned = ByteArray(32) { 3 }

        override fun pump(): Int = failPump?.let { throw it } ?: 1
        override fun phase(): SapPairingSession.Phase = phase
        override fun sas(): String? = null
        override fun failure(): SapPairingDriver.Outcome? = failure
        override suspend fun confirm(peerName: String): SapPairingDriver.Outcome {
            failConfirm?.let { throw it }
            confirmed += peerName
            phase = SapPairingSession.Phase.PAIRED
            return SapPairingDriver.Outcome.Paired("fp")
        }
        override fun reject(): SapPairingDriver.Outcome = SapPairingDriver.Outcome.RejectedByUser
        override suspend fun retryPersist(peerName: String): SapPairingDriver.Outcome =
            SapPairingDriver.Outcome.NotAtCompareStep
        override fun pinnedPeerStatic(): ByteArray? = if (phase == SapPairingSession.Phase.PAIRED) pinned else null
        override fun close() = Unit
    }

    private val handshake = FakeHandshake()
    private var armed = true
    private var givenBack = 0
    private var failDeliver: Throwable? = null
    private val settled = mutableListOf<Pair<SapPairingDriver.Outcome, ByteArray?>>()
    private val faults = mutableListOf<Throwable>()
    private val endpoint = NfcPairingEndpoint(
        handshake, deliver = { failDeliver?.let { throw it } }, take = { null }, giveBack = { givenBack++ },
        takeConfirm = { armed },
        onSettled = { end ->
            when (end) {
                is NfcPairingEnd.Outcome -> settled += end.outcome to end.pinned
                is NfcPairingEnd.Fault -> faults += end.error
            }
        },
    )

    @Test
    fun `before the compare step nothing is confirmed, reported or spent`() {
        endpoint.pump()
        assertTrue(handshake.confirmed.isEmpty())
        assertTrue(settled.isEmpty())
        assertFalse(endpoint.isSpent())
    }

    @Test
    fun `at the compare step the card stands for the comparison - confirmed under the default name, reported once`() {
        handshake.phase = SapPairingSession.Phase.AWAITING_USER_CONFIRM
        endpoint.pump()
        endpoint.pump()
        assertEquals(listOf(SessionParams.DEFAULT_PEER_NAME), handshake.confirmed)
        assertEquals(SapPairingDriver.Outcome.Paired("fp"), settled.single().first)
        assertArrayEquals(handshake.pinned, settled.single().second)
        assertTrue(endpoint.isSpent())
    }

    @Test
    fun `a pairing disarmed before its compare step records nothing and reports nothing`() {
        armed = false
        handshake.phase = SapPairingSession.Phase.AWAITING_USER_CONFIRM
        endpoint.pump()
        assertTrue(handshake.confirmed.isEmpty())
        assertTrue(settled.isEmpty())
        assertTrue(endpoint.isSpent())
    }

    @Test
    fun `a failed handshake reports its failure with nothing pinned`() {
        handshake.phase = SapPairingSession.Phase.FAILED
        handshake.failure = SapPairingDriver.Outcome.CardMismatch
        endpoint.pump()
        assertEquals(SapPairingDriver.Outcome.CardMismatch, settled.single().first)
        assertNull(settled.single().second)
        assertTrue(endpoint.isSpent())
    }

    @Test
    fun `release gives the slot back and a pairing link carries no held request`() {
        endpoint.release()
        assertEquals(1, givenBack)
        assertFalse(endpoint.refuseHeld())
    }

    @Test
    fun `a confirm that throws reports the fault once and is rethrown, so the link ends`() {
        val boom = IllegalStateException("the roster write failed")
        handshake.failConfirm = boom
        handshake.phase = SapPairingSession.Phase.AWAITING_USER_CONFIRM
        assertThrows(IllegalStateException::class.java) { endpoint.pump() }
        // The coroutine machinery may hand back a copy of the exception: compare what it says.
        assertEquals(boom.message, faults.single().message)
        assertTrue(settled.isEmpty())
        assertTrue(endpoint.isSpent())
        endpoint.pump() // a spent endpoint confirms nothing again
        assertEquals("reported once", 1, faults.size)
        assertTrue(handshake.confirmed.isEmpty())
    }

    @Test
    fun `a pump or a delivery that throws reports the fault`() {
        handshake.failPump = IllegalStateException("pump")
        assertThrows(IllegalStateException::class.java) { endpoint.pump() }
        assertEquals("pump", faults.single().message)
        val other = NfcPairingEndpoint(
            FakeHandshake(), deliver = { throw IllegalArgumentException("frame") }, take = { null }, giveBack = {},
            takeConfirm = { true }, onSettled = { if (it is NfcPairingEnd.Fault) faults += it.error },
        )
        assertThrows(IllegalArgumentException::class.java) { other.deliverInbound(byteArrayOf(1)) }
        assertEquals("frame", faults.last().message)
        assertTrue(other.isSpent())
    }

    @Test
    fun `the slot is held by the handshake`() {
        assertTrue(endpoint.slotOwner === handshake)
    }
}
