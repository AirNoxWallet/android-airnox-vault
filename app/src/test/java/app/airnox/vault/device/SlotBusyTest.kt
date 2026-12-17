package app.airnox.vault.device

import app.airnox.vault.R
import app.airnox.vault.text.UiMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The busy refusal names the computer still holding the single slot: a bare "busy" reads as a fault on a device
 * its user believes is idle. */
class SlotBusyTest {

    @Test
    fun `a pairing occupant is named as a pairing, which has no verified peer yet`() {
        val line = SlotBusy.describe(SapSessionManager.Occupant.Pairing) { error("no lookup for a pairing") }
        assertEquals(SessionParams.BUSY_PAIRING, line)
    }

    @Test
    fun `a session occupant is named by the roster name the resolver returns`() {
        val hexAsked = mutableListOf<String>()
        val line = SlotBusy.describe(SapSessionManager.Occupant.Session("ab12cd34")) { hex ->
            hexAsked.add(hex)
            "Study desktop"
        }
        // The message and its argument, not `busyWith(...)` against itself, which would be a tautology.
        assertEquals(UiMessage.of(R.string.link_busy_with, "Study desktop"), line)
        assertEquals("the resolver is asked about the occupant's static", listOf("ab12cd34"), hexAsked)
    }

    @Test
    fun `a session whose record cannot be named still gets a concrete sentence`() {
        // The record may be gone (unpaired under the session) or unnamed; the refusal must not
        // degrade to the bare fallback — the occupant IS known, only its name is not. Its own whole
        // sentence, so it takes no argument at all.
        val line = SlotBusy.describe(SapSessionManager.Occupant.Session("ab12cd34")) { null }
        assertEquals(UiMessage.of(R.string.link_busy_with_unnamed), line)
        assertNotEquals("and it is not the bare fallback", SessionParams.BUSY, line)
    }

    @Test
    fun `an idle occupant falls back to the unnamed wording`() {
        // The slot freed between the refusal and the question — rare, and the honest answer is the
        // generic line, not an invented holder.
        val line = SlotBusy.describe(SapSessionManager.Occupant.Idle) { error("nothing to resolve") }
        assertEquals(SessionParams.BUSY, line)
    }

    @Test
    fun `the three wordings are distinct, so a user can tell the conditions apart`() {
        val pairing = SlotBusy.describe(SapSessionManager.Occupant.Pairing) { null }
        val session = SlotBusy.describe(SapSessionManager.Occupant.Session("00")) { null }
        val idle = SlotBusy.describe(SapSessionManager.Occupant.Idle) { null }
        assertTrue(pairing != session && session != idle && pairing != idle)
    }

    @Test(timeout = 10_000)
    fun `line over an idle manager answers the bare fallback and never touches the roster`() {
        // An idle refusal must not read the roster at all: that read exists only to name the holder of a session.
        val line = kotlinx.coroutines.runBlocking { SlotBusy.line(SapSessionManager(RefusingGate)) }
        assertEquals(SessionParams.BUSY, line)
    }

    /** A gate that refuses to open anything — the manager exists here only to answer occupant() = Idle. */
    private object RefusingGate : DeviceGate {
        override suspend fun openSession(
            appPassword: CharArray,
            connectedStatic: ByteArray,
            transport: app.airnox.vault.transport.SapSession.Transport,
            schemaMin: Int,
            schemaMax: Int,
            maxFramePayload: Int,
            maxMessageSize: Int,
        ) = throw UnsupportedOperationException("no endpoints in a unit test")

        override suspend fun openPairingSession(
            appPassword: CharArray,
            transport: app.airnox.vault.transport.SapPairingSession.Transport,
            maxFramePayload: Int,
            maxMessageSize: Int,
            card: app.airnox.vault.transport.HostCardUri.HostCard?,
        ): app.airnox.vault.transport.SapPairingSession =
            throw UnsupportedOperationException("no endpoints in a unit test")

        override suspend fun recordPairedPeer(
            staticPub: ByteArray,
            name: String,
            transport: app.airnox.vault.transport.SapPairingSession.Transport,
        ) = throw UnsupportedOperationException("no endpoints in a unit test")

        override suspend fun persistPeerCounter(connectedStatic: ByteArray, counter: ULong): Boolean = true
        override suspend fun removePeer(connectedStatic: ByteArray): Boolean = false
        override suspend fun nameDesktop(connectedStatic: ByteArray, advertisedModel: String): Boolean = false
        override suspend fun unbindWallet(connectedStatic: ByteArray, walletId: String): Boolean = false
    }
}
