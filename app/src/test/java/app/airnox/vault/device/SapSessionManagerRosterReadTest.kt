package app.airnox.vault.device

import app.airnox.vault.transport.HostCardUri
import app.airnox.vault.transport.NativePeerStore
import app.airnox.vault.transport.SapPairingSession
import app.airnox.vault.transport.SapSession
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The roster read that names a session's desktop for the journal, in [SapSessionManager.open]: a cancelled read cancels
 * the open before any endpoint exists, and a read that fails any other way costs the name alone. */
class SapSessionManagerRosterReadTest {

    private class Gate(private val read: () -> List<NativePeerStore.Peer>) : DeviceGate, PeerDirectory {
        var opens = 0

        override suspend fun pairedPeers(): List<NativePeerStore.Peer> = read()

        override suspend fun openSession(
            appPassword: CharArray,
            connectedStatic: ByteArray,
            transport: SapSession.Transport,
            schemaMin: Int,
            schemaMax: Int,
            maxFramePayload: Int,
            maxMessageSize: Int,
        ): SapSession {
            opens++
            throw UnsupportedOperationException("no endpoints in a unit test")
        }

        override suspend fun openPairingSession(
            appPassword: CharArray,
            transport: SapPairingSession.Transport,
            maxFramePayload: Int,
            maxMessageSize: Int,
            card: HostCardUri.HostCard?,
        ): SapPairingSession = throw UnsupportedOperationException("no endpoints in a unit test")

        override suspend fun recordPairedPeer(staticPub: ByteArray, name: String, transport: SapPairingSession.Transport) =
            throw UnsupportedOperationException("no endpoints in a unit test")

        override suspend fun persistPeerCounter(connectedStatic: ByteArray, counter: ULong): Boolean = true
        override suspend fun removePeer(connectedStatic: ByteArray): Boolean = false
        override suspend fun nameDesktop(connectedStatic: ByteArray, advertisedModel: String): Boolean = false
        override suspend fun unbindWallet(connectedStatic: ByteArray, walletId: String): Boolean = false
        override suspend fun changeGrant(connectedStatic: ByteArray, change: GrantChange): Set<String>? = null
        override suspend fun setProAllowed(connectedStatic: ByteArray, allowed: Boolean): Boolean = false
        override suspend fun forgetPeer(connectedStatic: ByteArray): Boolean = false
    }

    private suspend fun open(gate: Gate) = SapSessionManager(gate, journal = { null }).open(
        CharArray(0), ByteArray(32) { 0x5d }, SapSession.Transport.BLE, 1, 1, 180, 4096,
    )

    @Test(timeout = 10_000)
    fun `a cancelled roster read cancels the open before any endpoint is opened`() {
        val gate = Gate { throw CancellationException("the caller left") }
        try {
            runBlocking { open(gate) }
            fail("the open went on past a cancelled roster read")
        } catch (e: CancellationException) {
            assertEquals("the caller left", e.message)
        }
        assertEquals("no endpoint to release", 0, gate.opens)
    }

    @Test(timeout = 10_000)
    fun `a roster read that fails costs the journal its name, not the session`() {
        val gate = Gate { throw IOException("unreadable") }
        try {
            runBlocking { open(gate) }
            fail("the gate of this test opens nothing")
        } catch (e: UnsupportedOperationException) {
            assertTrue(e.message.orEmpty().startsWith("no endpoints"))
        }
        assertEquals(1, gate.opens)
        assertFalse(runBlocking { SapSessionManager(gate, journal = { null }).isBusy() })
    }
}
