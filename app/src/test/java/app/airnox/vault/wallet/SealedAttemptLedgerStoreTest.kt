package app.airnox.vault.wallet

import app.airnox.vault.crypto.RotatingSeal
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** The ledger on disk: what it reads back, and every way an older or edited ledger fails to read; while the device
 * is locked nothing is read or written, and the throttle over it keeps the record and its free failures. */
class SealedAttemptLedgerStoreTest {
    /** A software seal whose key changes on [rotate], like the hardware one; it refuses to seal or open when [locked]. */
    private class FakeSeal : RotatingSeal {
        var generation = 0
        var keyed = false
        var locked = false
        var lockOnUnwrap = false
        var unwraps = 0
        private fun key() = SecretKeySpec(ByteArray(32) { (it + generation).toByte() }, "AES")
        override fun hasSealed() = keyed
        override fun rotate() { generation++; keyed = false }
        override fun wrap(plaintext: ByteArray): ByteArray {
            check(!locked) { "the device is locked" }
            keyed = true
            val iv = ByteArray(12) { it.toByte() }
            val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key(), GCMParameterSpec(128, iv)) }
            return iv + c.doFinal(plaintext)
        }
        override fun unwrap(wrapped: ByteArray): ByteArray {
            unwraps++
            if (lockOnUnwrap) locked = true
            check(!locked) { "the device is locked" }
            val c = Cipher.getInstance("AES/GCM/NoPadding")
                .apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, wrapped.copyOfRange(0, 12))) }
            return c.doFinal(wrapped, 12, wrapped.size - 12)
        }
    }

    private val dir = File.createTempFile("ledger", "").apply { delete(); mkdirs() }
    private val seal = FakeSeal()
    private val store = SealedAttemptLedgerStore(dir, seal) { seal.locked }
    private val file = File(dir, SealedAttemptLedgerStore.FILE_NAME)

    private class Clock(var elapsed: Long = 1_000_000L) : ThrottleClock {
        override fun elapsedMs() = elapsed
        override fun boot() = 7
    }

    private val clock = Clock()
    private val throttle = UnlockThrottle(store, clock)

    @After fun cleanup() { dir.deleteRecursively() }

    @Test fun nothingWrittenReadsAsNoRecord() = assertNull(store.read())

    @Test fun aRecordReadsBackAsWritten() {
        val r = AttemptRecord(failures = 6, boot = 42, atElapsedMs = 123_456_789L)
        store.write(r)
        assertEquals(r, store.read())
    }

    @Test fun eachWriteReplacesTheKey() {
        store.write(AttemptRecord(1, 1, 1L))
        store.write(AttemptRecord(2, 1, 2L))
        assertEquals(2, seal.generation)
    }

    @Test fun anOlderCopyCopiedBackDoesNotRead() {
        store.write(AttemptRecord(1, 1, 1L))
        val older = file.readBytes()
        store.write(AttemptRecord(9, 1, 2L))
        file.writeBytes(older)
        assertThrows(Exception::class.java) { store.read() }
    }

    @Test fun anEditedLedgerDoesNotRead() {
        store.write(AttemptRecord(9, 1, 2L))
        val bytes = file.readBytes()
        bytes[bytes.size - 20] = (bytes[bytes.size - 20].toInt() xor 1).toByte()
        file.writeBytes(bytes)
        assertThrows(Exception::class.java) { store.read() }
    }

    @Test fun aDeletedLedgerWhoseKeyRemainsDoesNotReadAsFresh() {
        store.write(AttemptRecord(9, 1, 2L))
        file.delete()
        assertThrows(Exception::class.java) { store.read() }
    }

    @Test fun nothingIsReadWhileTheDeviceIsLocked() {
        store.write(AttemptRecord(1, 7, 1L))
        seal.locked = true
        assertThrows(LedgerLockedException::class.java) { store.read() }
        assertEquals(0, seal.unwraps)
    }

    @Test fun aReadTheDeviceLocksUnderIsNoVerdict() {
        store.write(AttemptRecord(1, 7, 1L))
        seal.lockOnUnwrap = true
        assertThrows(LedgerLockedException::class.java) { store.read() }
    }

    @Test fun aWriteWhileTheDeviceIsLockedKeepsTheKeyAndTheLedger() {
        store.write(AttemptRecord(1, 7, 1L))
        seal.locked = true
        assertThrows(LedgerLockedException::class.java) { store.write(AttemptRecord(5, 7, 2L)) }
        assertEquals(1, seal.generation)
        seal.locked = false
        assertEquals(AttemptRecord(1, 7, 1L), store.read())
    }

    @Test fun theWaitReadAtABackgroundLockLeavesTheLedgerAsItWas() {
        assertEquals(0L, throttle.begin()) // one wrong password, counted
        seal.locked = true // the app locks in the background with the device locked; the lock screen reads its wait
        val atTheLock = runCatching { throttle.remainingMs() }
        seal.locked = false
        assertEquals(0L, throttle.remainingMs())
        assertEquals(AttemptRecord(1, 7, clock.elapsed), store.read())
        assertTrue(atTheLock.exceptionOrNull() is LedgerLockedException)
    }

    @Test fun aLedgerThatDoesNotVerifyWithTheDeviceUnlockedStillCostsTheFirstWait() {
        store.write(AttemptRecord(1, 7, 1L))
        val bytes = file.readBytes()
        bytes[bytes.size - 20] = (bytes[bytes.size - 20].toInt() xor 1).toByte()
        file.writeBytes(bytes)
        assertEquals(UnlockThrottle.FIRST_DELAY_MS, throttle.remainingMs())
        assertEquals(UnlockThrottle.FREE_FAILURES + 1, store.read()?.failures)
    }

    @Test fun aKeyLostForGoodRecoversThroughTheTamperRule() {
        store.write(AttemptRecord(1, 7, 1L))
        seal.rotate() // the key invalidated for good: the ledger no longer opens with the device unlocked
        assertEquals(UnlockThrottle.FIRST_DELAY_MS, throttle.remainingMs())
        clock.elapsed += UnlockThrottle.FIRST_DELAY_MS
        assertEquals(0L, throttle.begin())
        assertEquals(UnlockThrottle.FREE_FAILURES + 2, store.read()?.failures)
    }
}
