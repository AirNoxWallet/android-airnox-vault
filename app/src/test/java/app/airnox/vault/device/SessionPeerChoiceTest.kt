package app.airnox.vault.device

import app.airnox.vault.transport.NativePeerStore
import app.airnox.vault.transport.SapPairingSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure-JVM coverage for the "WHICH desktop?" rule. */
class SessionPeerChoiceTest {

    private fun peer(b: Byte, name: String = "desktop $b") = NativePeerStore.Peer(
        staticPub = ByteArray(32) { b },
        name = name,
        boundWallets = emptySet(),
        proAllowed = false,
        lastSeen = 1_700_000_000L,
        transport = SapPairingSession.Transport.BLE,
        counter = null,
    )

    @Test
    fun anEmptyRosterIsNone() {
        assertEquals(SessionPeerChoice.None, SessionPeerChoice.resolve(emptyList()))
    }

    @Test
    fun oneKnownDesktopNeedsNoAsking() {
        val only = peer(1)
        val choice = SessionPeerChoice.resolve(listOf(only))
        assertTrue(choice is SessionPeerChoice.Single)
        assertSame(only, (choice as SessionPeerChoice.Single).peer)
    }

    @Test
    fun severalDesktopsAreAmbiguousRatherThanTheFirstOne() {
        // Two paired desktops must reach the user, not a guess.
        val peers = listOf(peer(1), peer(2), peer(3))
        val choice = SessionPeerChoice.resolve(peers)
        assertTrue(choice is SessionPeerChoice.Ambiguous)
        assertEquals(peers, (choice as SessionPeerChoice.Ambiguous).peers)
    }

    @Test
    fun aNamedStaticSelectsThatPeerEvenWhenItIsNotTheFirst() {
        val peers = listOf(peer(1), peer(2), peer(3))
        val choice = SessionPeerChoice.resolve(peers, named = ByteArray(32) { 3 })
        assertTrue(choice is SessionPeerChoice.Single)
        assertEquals("desktop 3", (choice as SessionPeerChoice.Single).peer.name)
    }

    @Test
    fun aNamedStaticSelectsBySeparateArrayInstance() {
        // Resolution is by CONTENT: the caller's copy of the static is a different array than the roster's.
        val only = peer(7)
        val choice = SessionPeerChoice.resolve(listOf(only), named = ByteArray(32) { 7 })
        assertTrue(choice is SessionPeerChoice.Single)
    }

    @Test
    fun anUnknownStaticIsUnknownAndNeverASubstitute() {
        // Fail closed. Falling back to any paired peer would open a session for a desktop the user did not
        // choose — and, once the host card lands, for one the card did not name.
        val peers = listOf(peer(1), peer(2))
        assertEquals(SessionPeerChoice.Unknown, SessionPeerChoice.resolve(peers, named = ByteArray(32) { 9 }))
        // Even with a SINGLE paired desktop: a named-but-absent static is still not that one.
        assertEquals(
            SessionPeerChoice.Unknown,
            SessionPeerChoice.resolve(listOf(peer(1)), named = ByteArray(32) { 9 }),
        )
    }

    @Test
    fun anEmptyRosterOutranksANamedStatic() {
        assertEquals(SessionPeerChoice.None, SessionPeerChoice.resolve(emptyList(), named = ByteArray(32) { 1 }))
    }
}
