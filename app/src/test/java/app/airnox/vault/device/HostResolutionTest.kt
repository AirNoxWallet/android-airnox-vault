package app.airnox.vault.device

import app.airnox.vault.transport.NativePeerStore
import app.airnox.vault.transport.SapPairingSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** The known-host decision compares the content of the full static: the card's key is a fresh array, so comparing
 * references would answer "unknown" for every paired desktop. */
class HostResolutionTest {

    private fun peer(b: Byte, name: String = "desktop $b") = NativePeerStore.Peer(
        staticPub = ByteArray(32) { b },
        name = name,
        boundWallets = emptySet(),
        proAllowed = false,
        lastSeen = 1_700_000_000L,
        transport = SapPairingSession.Transport.QR,
        counter = null,
    )

    @Test
    fun aPairedStaticResolvesByContentToItsRecord() {
        val peers = listOf(peer(1), peer(2), peer(3))
        val record = HostResolution.knownHost(peers, ByteArray(32) { 2 }) // a SEPARATE array instance
        assertSame(peers[1], record)
    }

    @Test
    fun anUnknownStaticIsNull() {
        val peers = listOf(peer(1), peer(2))
        assertNull(HostResolution.knownHost(peers, ByteArray(32) { 9 }))
    }

    @Test
    fun anEmptyRosterKnowsNobody() {
        assertNull(HostResolution.knownHost(emptyList(), ByteArray(32) { 1 }))
    }

    @Test
    fun aPartialMatchIsNoMatch() {
        // 31 equal bytes + 1 differing must not resolve: the static is the authorization identity, and
        // "close" is a concept that must not exist for it.
        val roster = listOf(peer(5))
        val nearMiss = ByteArray(32) { 5 }.also { it[31] = 6 }
        assertNull(HostResolution.knownHost(roster, nearMiss))
    }

    @Test
    fun theFirstMatchingRecordWins() {
        // The roster is keyed by peer_id, so duplicates cannot happen in product; pin the tie-break anyway
        // so a future refactor cannot silently flip which record's name the user is shown.
        val a = peer(7, name = "first")
        val b = peer(7, name = "second")
        assertEquals("first", HostResolution.knownHost(listOf(a, b), ByteArray(32) { 7 })?.name)
    }
}
