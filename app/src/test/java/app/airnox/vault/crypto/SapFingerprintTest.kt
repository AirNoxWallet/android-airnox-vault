package app.airnox.vault.crypto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The fingerprint of a SAP static key: SHA-256(static)[:16] in lower-case hex. The expected values are computed
 * independently and must match the desktop's byte for byte. */
class SapFingerprintTest {

    @Test
    fun matchesTheGoldenForKnownInputs() {
        // SHA-256(0x00 * 32)[:16]
        assertEquals("66687aadf862bd776c8fc18b8e9f8e20", SapFingerprint.of(ByteArray(32)))
        // SHA-256(0x01 * 32)[:16]
        assertEquals("72cd6e8422c407fb6d098690f1130b7d", SapFingerprint.of(ByteArray(32) { 1 }))
    }

    @Test
    fun isThirtyTwoLowercaseHexChars() {
        val fp = SapFingerprint.of(ByteArray(32) { it.toByte() })
        assertEquals(32, fp.length)
        assertTrue("fingerprint must be lowercase hex", fp.all { it in "0123456789abcdef" })
    }

    @Test
    fun isDeterministicAndInputSensitive() {
        val a = ByteArray(32) { it.toByte() }
        val b = a.copyOf().also { it[0] = (it[0].toInt() xor 0x01).toByte() }
        assertEquals(SapFingerprint.of(a), SapFingerprint.of(a)) // deterministic
        assertNotEquals(SapFingerprint.of(a), SapFingerprint.of(b)) // a one-bit change flips it
    }
}
