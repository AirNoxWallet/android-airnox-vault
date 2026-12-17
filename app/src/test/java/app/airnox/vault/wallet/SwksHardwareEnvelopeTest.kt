package app.airnox.vault.wallet

import android.security.keystore.KeyProperties
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The seed's outer wrap without the Keystore: [SwksHardwareEnvelope.sealWith] and [SwksHardwareEnvelope.openWith]
 * take any AES-GCM Cipher, so a software key stands in for the windowed one. */
class SwksHardwareEnvelopeTest {
    private val key: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val frame = "a native SWKS seed frame".toByteArray()

    private fun wrapped(): ByteArray =
        SwksHardwareEnvelope.sealWith(Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key) }, frame)

    private fun decryptCipher(blob: ByteArray): Cipher = Cipher.getInstance("AES/GCM/NoPadding")
        .apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, blob.copyOfRange(1, 13))) }

    @Test
    fun `the wrap is version 3 and binds its header as AD`() {
        val blob = wrapped()
        assertEquals(3.toByte(), blob[0])
        assertTrue(SwksHardwareEnvelope.isCurrent(blob))
        val withAd = decryptCipher(blob).apply { updateAAD(blob, 0, 13) }
        assertArrayEquals(frame, withAd.doFinal(blob, 13, blob.size - 13))
        assertThrows(AEADBadTagException::class.java) { decryptCipher(blob).doFinal(blob, 13, blob.size - 13) }
    }

    @Test
    fun `the unwrap opens its own wrap and refuses a changed version byte`() {
        val blob = wrapped()
        assertArrayEquals(blob.copyOfRange(1, 13), SwksHardwareEnvelope.headerIv(blob))
        assertArrayEquals(frame, SwksHardwareEnvelope.openWith(decryptCipher(blob), blob))
        val flipped = blob.copyOf().also { it[0] = 2 }
        assertThrows(AEADBadTagException::class.java) { SwksHardwareEnvelope.openWith(decryptCipher(blob), flipped) }
    }

    @Test
    fun `an envelope of another version is refused before the key is touched`() {
        for (version in listOf<Byte>(1, 2, 4)) {
            val blob = byteArrayOf(version) + ByteArray(40)
            assertFalse("version $version", SwksHardwareEnvelope.isCurrent(blob))
            assertThrows(IllegalArgumentException::class.java) { SwksHardwareEnvelope.headerIv(blob) }
        }
    }

    @Test
    fun `an envelope too short for its header is refused`() {
        val blob = byteArrayOf(3) + ByteArray(12)
        assertFalse(SwksHardwareEnvelope.isCurrent(blob))
        assertFalse(SwksHardwareEnvelope.isCurrent(ByteArray(0)))
        assertThrows(IllegalArgumentException::class.java) { SwksHardwareEnvelope.headerIv(blob) }
    }

    @Test
    fun `one authentication opens the key for thirty seconds`() {
        assertEquals(30, SwksHardwareEnvelope.UNLOCK_AUTH_WINDOW_S)
    }

    @Test
    fun `only a strong biometric or the device credential opens the window`() {
        assertEquals(
            KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL,
            SwksHardwareEnvelope.UNLOCK_AUTHENTICATORS,
        )
    }

    @Test
    fun `a key read as missing once and then found opens, after one pause`() {
        val reads = ArrayDeque(listOf<SecretKey?>(null, key))
        val pauses = mutableListOf<Long>()
        assertSame(key, SwksHardwareEnvelope.readKey({ reads.removeFirst() }, { pauses.add(it) }))
        assertEquals(listOf(500L), pauses)
    }

    @Test
    fun `a key missing at three reads half a second apart is lost`() {
        var reads = 0
        val pauses = mutableListOf<Long>()
        assertThrows(SwksHardwareEnvelope.KeyLostException::class.java) {
            SwksHardwareEnvelope.readKey({ reads++; null }, { pauses.add(it) })
        }
        assertEquals(3, reads)
        assertEquals(listOf(500L, 500L), pauses)
    }

    @Test
    fun `a key read as missing once is kept, never replaced, while an envelope is sealed under it`() {
        val reads = ArrayDeque(listOf<SecretKey?>(null, key))
        val kept = SwksHardwareEnvelope.keyOrNew({ reads.removeFirst() }, {}, hasSealed = true) { error("a new key replaced the sealed one") }
        assertSame(key, kept)
    }

    @Test
    fun `a key missing at every read with an envelope sealed under it is lost, and no key is made`() {
        var reads = 0
        var made = 0
        assertThrows(SwksHardwareEnvelope.KeyLostException::class.java) {
            SwksHardwareEnvelope.keyOrNew({ reads++; null }, {}, hasSealed = true) { made++; key }
        }
        assertEquals(3, reads)
        assertEquals(0, made)
    }

    @Test
    fun `a key missing at every read with no envelope sealed is made once`() {
        var reads = 0
        var made = 0
        assertSame(key, SwksHardwareEnvelope.keyOrNew({ reads++; null }, {}, hasSealed = false) { made++; key })
        assertEquals(3, reads)
        assertEquals(1, made)
    }
}
