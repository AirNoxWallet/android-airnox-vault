package app.airnox.vault.transport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The BLE GATT profile, pinned to the byte: the UUIDs are a shipped wire contract, and both ends must compute the
 * same frame budget from the negotiated MTU. */
class BleProfileTest {

    private fun canonicalUuid(s: String): Boolean {
        if (s.length != 36) return false
        for (i in s.indices) {
            val c = s[i]
            val dash = i == 8 || i == 13 || i == 18 || i == 23
            if (dash) {
                if (c != '-') return false
            } else if (!((c in '0'..'9') || (c in 'a'..'f'))) {
                return false
            }
        }
        return true
    }

    @Test
    fun theThreeCharacteristicUuidsAreCanonicalDistinctAndPinned() {
        // Three, not four: the service UUID is derived per window ([RendezvousUuid]).
        for (u in listOf(BleProfile.RX_UUID, BleProfile.TX_UUID, BleProfile.CONTROL_UUID)) {
            assertTrue("canonical: $u", canonicalUuid(u))
        }
        assertNotEquals(BleProfile.RX_UUID, BleProfile.TX_UUID)
        assertNotEquals(BleProfile.TX_UUID, BleProfile.CONTROL_UUID)
        assertNotEquals(BleProfile.RX_UUID, BleProfile.CONTROL_UUID)
        // The exact minted values — a re-mint on either side is a silent incompatibility, so pin them.
        assertEquals("161dc9a1-aef3-4129-a2ad-739318c49795", BleProfile.RX_UUID)
        assertEquals("a6c903c0-e070-405d-ad7b-0a3bd905e458", BleProfile.TX_UUID)
        assertEquals("c29519bf-4366-48e4-a415-ea2e9a80ab68", BleProfile.CONTROL_UUID)
    }

    @Test
    fun theFrameBudgetMatchesTheDesktopFormula() {
        // The floor: MTU 23 -> 20 B ATT payload -> 6 B after the 14-byte layer-1 header.
        assertEquals(6, BleProfile.MIN_FRAME_PAYLOAD)
        assertEquals(BleProfile.MIN_FRAME_PAYLOAD, BleProfile.maxFramePayload(BleProfile.ATT_DEFAULT_MTU))
        // Unknown / nonsense MTUs floor to MIN, never a negative or wrapped budget.
        assertEquals(6, BleProfile.maxFramePayload(-1))
        assertEquals(6, BleProfile.maxFramePayload(0))
        assertEquals(6, BleProfile.maxFramePayload(22))
        // The typical Android negotiation (247), BlueZ's 512, and the attribute cap from 515 on.
        assertEquals(247 - 3 - 14, BleProfile.maxFramePayload(247))
        assertEquals(512 - 3 - 14, BleProfile.maxFramePayload(512))
        assertEquals(512 - 14, BleProfile.maxFramePayload(515))
        assertEquals(512 - 14, BleProfile.maxFramePayload(516))
        assertEquals(512 - 14, BleProfile.maxFramePayload(517))
        // Above the ATT maximum is clamped, not trusted.
        assertEquals(BleProfile.maxFramePayload(517), BleProfile.maxFramePayload(10_000))
        // No MTU yields a frame a notification cannot carry: Android refuses a value over 512 bytes.
        for (mtu in -1..10_000) {
            assertTrue(
                "a frame at mtu=$mtu fits the attribute cap",
                BleProfile.maxFramePayload(mtu) + BleProfile.FRAME_HEADER_SIZE <= BleProfile.GATT_MAX_ATTR_LEN,
            )
        }
        // Nor one the desktop's write misses: it writes mtu - 5 - 14 and this phone admits every such frame.
        for (mtu in 23..517) {
            assertTrue("the desktop's write fits at mtu=$mtu", mtu - 5 - 14 <= BleProfile.maxFramePayload(mtu))
        }
        // Monotone: a larger MTU never yields a smaller budget.
        var prev = 0
        for (mtu in 23..517) {
            val b = BleProfile.maxFramePayload(mtu)
            assertTrue("monotone at mtu=$mtu", b >= prev)
            prev = b
        }
    }
}
