package app.airnox.vault.journal

import app.airnox.vault.crypto.HardwareEnvelope
import app.airnox.vault.crypto.HardwareEnvelopeLockedException
import app.airnox.vault.crypto.SeedKeystore
import java.io.IOException
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** A [JournalKey] on the JVM: a random AES key per [create], a "frame" that is the mode, the password and the key
 * in the clear (the native frame's behaviour without its Argon2id), and AES-GCM with the place as AAD for
 * segments. */
class FakeJournalKey : JournalKey {
    private val random = SecureRandom()
    private var key: ByteArray? = null
    private var staged: ByteArray? = null
    private var gen = 0L
    var nextOpen: JournalKeyOpen? = null
    @Volatile var failSeal = false
    var opens = 0
    var creates = 0
    @Volatile var sealDelayMs = 0L
    var onGeneration: () -> Unit = {}

    override val held: Boolean @Synchronized get() = key != null

    // [onGeneration] runs after the read: a close there is a lock landing during the Argon2id that follows.
    override fun generation(): Long = synchronized(this) { gen }.also { onGeneration() }

    @Synchronized
    override fun create(password: CharArray, cost: SeedKeystore.KdfCost): ByteArray {
        creates++
        val k = ByteArray(32).also { random.nextBytes(it) }
        staged = k
        return frameOf(JOURNAL_MODE, password, k)
    }

    @Synchronized
    override fun commit(generation: Long): Boolean {
        val s = staged ?: return false
        staged = null
        if (generation != gen) return false
        key = s
        return true
    }

    @Synchronized
    override fun open(password: CharArray, frame: ByteArray, generation: Long): JournalKeyOpen {
        opens++
        nextOpen?.let { nextOpen = null; return it }
        val mode = frame[0]
        val pwLen = frame[1].toInt()
        val pw = String(frame, 2, pwLen, Charsets.UTF_8)
        if (pw != String(password)) return JournalKeyOpen.WRONG_PASSWORD
        if (mode != JOURNAL_MODE) return JournalKeyOpen.NOT_A_JOURNAL_KEY
        if (generation != gen) return JournalKeyOpen.OVERTAKEN
        key = frame.copyOfRange(2 + pwLen, frame.size)
        return JournalKeyOpen.OPENED
    }

    @Synchronized
    override fun reseal(password: CharArray, cost: SeedKeystore.KdfCost): ByteArray =
        frameOf(JOURNAL_MODE, password, key ?: throw JournalKeyUnavailableException("not held"))

    @Synchronized
    override fun close() {
        key = null
        staged = null
        gen++
    }

    override fun seal(aad: ByteArray, plaintext: ByteArray): ByteArray {
        if (sealDelayMs > 0) Thread.sleep(sealDelayMs)
        if (failSeal) throw IOException("disk full")
        val k = synchronized(this) { key } ?: throw JournalKeyUnavailableException("not held")
        val iv = ByteArray(12).also { random.nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(k, "AES"), GCMParameterSpec(128, iv))
            updateAAD(aad)
        }
        return iv + c.doFinal(plaintext)
    }

    override fun open(aad: ByteArray, sealed: ByteArray): ByteArray {
        val k = synchronized(this) { key } ?: throw JournalKeyUnavailableException("not held")
        require(sealed.size >= 28) { "short" }
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(k, "AES"), GCMParameterSpec(128, sealed.copyOfRange(0, 12)))
            updateAAD(aad)
        }
        return c.doFinal(sealed, 12, sealed.size - 12)
    }

    companion object {
        const val JOURNAL_MODE: Byte = 0xA2.toByte()

        fun frameOf(mode: Byte, password: CharArray, key: ByteArray): ByteArray {
            val pw = String(password).toByteArray(Charsets.UTF_8)
            return byteArrayOf(mode, pw.size.toByte()) + pw + key
        }
    }
}

/** A device envelope on the JVM: a marker byte, then the bytes; [locked] refuses as the Keystore does when locked. */
class FakeJournalEnvelope : HardwareEnvelope {
    var locked = false
    var wraps = 0

    override fun wrap(plaintext: ByteArray): ByteArray {
        if (locked) throw HardwareEnvelopeLockedException("locked")
        wraps++
        return byteArrayOf(MARK) + plaintext
    }

    override fun unwrap(wrapped: ByteArray): ByteArray {
        if (locked) throw HardwareEnvelopeLockedException("locked")
        require(wrapped.isNotEmpty()) { "empty" }
        if (wrapped[0] != MARK) throw AEADBadTagException("tag")
        return wrapped.copyOfRange(1, wrapped.size)
    }

    private companion object {
        const val MARK: Byte = 0x5A
    }
}
