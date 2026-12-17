package app.airnox.vault.transport

import app.airnox.vault.transport.NfcApduGate.Readiness
import app.airnox.vault.transport.NfcApduGate.Route
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/** The refusal words the desktop reads and the SELECT's identity bytes its parser takes. */
class NfcApduGateTest {

    private val aid = hex("F04149524E4F5801")
    private val select = hex("00A4040008") + aid + hex("00")
    private val get = hex("8002000000")

    @Test
    fun `a serving phone answers its identity to the product SELECT and hands link commands to the card`() {
        assertEquals(Route.Identity, NfcApduGate.route(select, aid, Readiness.ARMED, keyguardLocked = false))
        assertEquals(Route.Card, NfcApduGate.route(get, aid, Readiness.ARMED, keyguardLocked = false))
    }

    @Test
    fun `a locked phone or app says not found, as the operating system does`() {
        for (cmd in listOf(select, get)) {
            assertEquals(Route.Refuse(0x6A82), NfcApduGate.route(cmd, aid, Readiness.ARMED, keyguardLocked = true))
            assertEquals(Route.Refuse(0x6A82), NfcApduGate.route(cmd, aid, Readiness.LOCKED, keyguardLocked = false))
        }
    }

    @Test
    fun `an app behind another one says keep it in front`() {
        for (cmd in listOf(select, get)) {
            assertEquals(Route.Refuse(0x6985), NfcApduGate.route(cmd, aid, Readiness.BACKGROUND, keyguardLocked = false))
        }
    }

    @Test
    fun `an open wallet choice answers the SELECT and every link command no wallet is chosen yet`() {
        val open = hex("80030000") + hex("01") + hex("00")
        for (cmd in listOf(select, get, open)) {
            assertEquals(Route.Refuse(0x6984), NfcApduGate.route(cmd, aid, Readiness.WALLET_CHOICE, keyguardLocked = false))
            assertEquals(
                "a locked keyguard still says not found",
                Route.Refuse(0x6A82),
                NfcApduGate.route(cmd, aid, Readiness.WALLET_CHOICE, keyguardLocked = true),
            )
        }
        val other = hex("00A4040008F04149524E4F5850")
        assertEquals(Route.Refuse(0x6A82), NfcApduGate.route(other, aid, Readiness.WALLET_CHOICE, keyguardLocked = false))
        assertEquals(0x6984, NfcApduGate.SW_WALLET_CHOICE_PENDING)
    }

    @Test
    fun `an OPEN while another link holds the slot is refused, and nothing else asks about the slot`() {
        val open = hex("80030000") + hex("01") + hex("00")
        var asked = 0
        val taken = { asked++; true }
        assertEquals(Route.Refuse(0x6985), NfcApduGate.route(open, aid, Readiness.ARMED, false, taken))
        assertEquals(Route.Card, NfcApduGate.route(open, aid, Readiness.ARMED, false) { false })
        assertEquals(Route.Card, NfcApduGate.route(get, aid, Readiness.ARMED, false, taken))
        assertEquals(Route.Identity, NfcApduGate.route(select, aid, Readiness.ARMED, false, taken))
        assertEquals(1, asked)
    }

    @Test
    fun `a keyguard that cannot be read counts as locked`() {
        assertEquals(true, NfcApduGate.keyguardLocked(null))
        assertEquals(true, NfcApduGate.keyguardLocked(true))
        assertEquals(false, NfcApduGate.keyguardLocked(false))
    }

    @Test
    fun `another AID is never answered`() {
        val other = hex("00A4040008F04149524E4F5850")
        assertEquals(Route.Refuse(0x6A82), NfcApduGate.route(other, aid, Readiness.ARMED, keyguardLocked = false))
    }

    @Test
    fun `a SELECT is read with or without its Le, and nothing else is a SELECT`() {
        assertArrayEquals(aid, NfcApduGate.selectedAid(select))
        assertArrayEquals(aid, NfcApduGate.selectedAid(hex("00A4040008") + aid))
        assertNull(NfcApduGate.selectedAid(hex("00A4040C08") + aid))
        assertNull(NfcApduGate.selectedAid(hex("00A4040009") + aid))
        assertNull(NfcApduGate.selectedAid(get))
        assertArrayEquals(hex("6985"), NfcApduGate.status(0x6985))
    }

    @Test
    fun `the SELECT answer is the SAP range and the card's challenge, nothing else`() {
        val challenge = ByteArray(16) { (0xC0 + it).toByte() }
        val expected = hex("0001" + "0001") + challenge + hex("9000")
        assertArrayEquals("SAP 1 to 1, the challenge, then 9000: no name, no version", expected, NfcIdentity.answer(challenge))
        assertEquals("20 bytes and the status word", 22, NfcIdentity.answer(ByteArray(16)).size)
        assertThrows(IllegalArgumentException::class.java) { NfcIdentity.answer(ByteArray(15)) }
    }

    private fun hex(s: String): ByteArray = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
}
