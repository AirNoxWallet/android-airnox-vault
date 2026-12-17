package app.airnox.vault.ui.pairing

import app.airnox.vault.R
import app.airnox.vault.transport.SapPairingSession
import java.time.Instant
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The UI-side value types that stand between a durable peer record and what a user reads off the screen. */
class PairingModelsTest {

    @Test
    fun `every core transport maps to exactly one display transport`() {
        // Total by construction (the mapping is an exhaustive `when`), asserted here so a NEW core transport
        // cannot be quietly folded onto an existing label — under which a record would be shown as a link it
        // was never established over.
        assertEquals(PairingTransport.BLE, PairingTransport.ofCore(SapPairingSession.Transport.BLE))
        assertEquals(PairingTransport.QR, PairingTransport.ofCore(SapPairingSession.Transport.QR))
        assertEquals(PairingTransport.LOOPBACK, PairingTransport.ofCore(SapPairingSession.Transport.LOOPBACK))
        assertEquals(PairingTransport.NFC, PairingTransport.ofCore(SapPairingSession.Transport.NFC))

        val labels = SapPairingSession.Transport.entries.map { PairingTransport.ofCore(it) }
        assertEquals("no two core transports share a label", labels.size, labels.toSet().size)
    }

    @Test
    fun `a never-contacted peer is not dated 1970`() {
        // 0 is what a pairing WRITES — the record exists, no session has run yet. Formatting it as an epoch
        // date would claim a session that never happened.
        assertEquals(R.string.pairing_no_session_yet, lastSeenLabel(0L).text)
        assertEquals(R.string.pairing_no_session_yet, lastSeenLabel(-1L).text)
    }

    @Test
    fun `an unreadable clock is said to be unreadable`() {
        // last_seen is documented as an UNTRUSTED clock; past a representable date the honest answer is that
        // this is not a timestamp, not a date computed from overflowed arithmetic.
        assertEquals(R.string.pairing_unreadable_clock, lastSeenLabel(Long.MAX_VALUE).text)
        // A representable clock says so with the date beside it, and the date is a fixed sortable
        // spelling rather than one a locale may restyle — it describes an UNTRUSTED value.
        val dated = lastSeenLabel(1_700_000_000L)
        assertEquals(R.string.pairing_last_seen, dated.text)
        assertTrue(dated.formatted, dated.formatted.startsWith("20"))
    }

    @Test
    fun `a peer copies its identity in and out`() {
        val bytes = ByteArray(32) { 0x11 }
        val peer = peer(bytes)

        bytes.fill(0x22) // a caller mutating what it handed over
        assertFalse("the peer kept its own copy", peer.staticPub.contentEquals(bytes))

        peer.staticPub.fill(0x33) // a caller mutating what it was handed
        assertTrue("and hands out copies too", peer.staticPub.contentEquals(ByteArray(32) { 0x11 }))
    }

    @Test
    fun `peers compare by value, not by array identity`() {
        // A re-read after a write rebuilds every peer. Reference equality on the static would report an
        // unchanged row as changed — and an ACL edit on the SAME array as unchanged.
        assertEquals(peer(ByteArray(32) { 0x11 }), peer(ByteArray(32) { 0x11 }))
        assertEquals(
            peer(ByteArray(32) { 0x11 }).hashCode(),
            peer(ByteArray(32) { 0x11 }).hashCode(),
        )
        assertNotEquals(peer(ByteArray(32) { 0x11 }), peer(ByteArray(32) { 0x12 }))
        assertNotEquals(
            peer(ByteArray(32) { 0x11 }, bound = listOf("w1")),
            peer(ByteArray(32) { 0x11 }),
        )
    }

    private fun peer(staticPub: ByteArray, bound: List<String> = emptyList()) = Peer(
        staticPub = staticPub,
        id = "fp",
        name = "desktop",
        transport = PairingTransport.BLE,
        boundWallets = bound,
        proAllowed = false,
        lastSeen = 0L,
    )

    // ---- a desktop long without contact -------------------------------------------------------------

    private val now = 1_800_000_000L
    private val limit = LONG_UNSEEN_DAYS * 86_400L

    @Test
    fun `the mark is thirty days, one named constant`() {
        assertEquals(30, LONG_UNSEEN_DAYS)
    }

    @Test
    fun `past thirty days a desktop is marked, at thirty days not yet`() {
        assertTrue(isLongUnseen(now - limit - 1, now))
        assertTrue(isLongUnseen(1L, now))
        assertFalse(isLongUnseen(now - limit, now))
        assertFalse(isLongUnseen(now - limit + 1, now))
        assertFalse(isLongUnseen(now, now))
    }

    @Test
    fun `a desktop never contacted since pairing is not marked`() {
        // 0 is what a pairing writes, and the record keeps no pairing time to measure from.
        assertFalse(isLongUnseen(0L, now))
        assertFalse(isLongUnseen(-1L, now))
        assertNull(longUnseenCaption(0L, now))
    }

    @Test
    fun `a last seen in the future or past a readable date is not marked`() {
        assertFalse(isLongUnseen(now + 1, now))
        assertFalse(isLongUnseen(now + limit * 10, now))
        assertFalse(isLongUnseen(Long.MAX_VALUE, now))
        // A phone clock far ahead still never marks a clock this UI cannot render (past 9999-12-31).
        assertFalse(isLongUnseen(253_402_300_800L, Long.MAX_VALUE))
        assertTrue(isLongUnseen(253_402_300_799L, Long.MAX_VALUE))
        assertNull(longUnseenCaption(now + 1, now))
    }

    @Test
    fun `the caption follows the rule`() {
        assertEquals(R.plurals.pairing_not_seen_for_days, longUnseenCaption(now - limit - 1, now))
        assertNull(longUnseenCaption(now - limit, now))
    }

    // ---- which step holds the device's single link -------------------------------------------------

    @Test
    fun `the steps that run a handshake hold the link`() {
        assertTrue(PairingStep.BleAdvertise.ownsTheLink())
        assertTrue(PairingStep.QrPairing.ownsTheLink())
        assertTrue(PairingStep.SasCompare.ownsTheLink())
    }

    @Test
    fun `the grant holds it too, because a sync follows it`() {
        // The handshake has already released the slot by then, but the next thing this step does is open a
        // SESSION for the sync — and a card-free responder armed in between would be racing it.
        assertTrue(PairingStep.Grant("aa".repeat(32)).ownsTheLink())
    }

    @Test
    fun `looking at the roster holds nothing`() {
        // The Devices TAB is not a reason to make this phone unfindable, and opening a peer row to read it
        // must not kill a live sync. Both screens' roster writes fail loud on a busy slot already.
        assertFalse(PairingStep.Peers.ownsTheLink())
        assertFalse(PairingStep.PeerDetail("peer-1").ownsTheLink())
        assertFalse(PairingStep.Success.ownsTheLink())
    }

    @Test
    fun `the production clock counts epoch seconds, and a desktop seen a minute ago is not marked`() {
        val core = Instant.now().epochSecond
        assertTrue("within a day of the epoch-seconds clock", abs(wallClockSeconds() - core) < 86_400L)
        assertFalse(isLongUnseen(core - 60, wallClockSeconds()))
    }
}
