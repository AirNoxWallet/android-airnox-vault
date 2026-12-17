package app.airnox.vault.wallet

import app.airnox.vault.crypto.RotatingSeal
import app.airnox.vault.crypto.SealedDocumentFile
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer

/** The unlock ledger on disk: one record under a hardware key replaced on every write ([RotatingSeal]). While
 * [deviceLocked] a read or a write refuses before it touches the file or the key. */
class SealedAttemptLedgerStore(
    private val dir: File,
    private val seal: RotatingSeal,
    private val deviceLocked: () -> Boolean,
) : AttemptLedgerStore {
    private val file get() = File(dir, FILE_NAME)
    private val sealed = SealedDocumentFile("unlock attempts")

    override fun read(): AttemptRecord? {
        if (deviceLocked()) throw LedgerLockedException()
        if (!file.isFile) {
            if (seal.hasSealed()) throw IOException("unlock attempts: the ledger is gone but its key is not")
            return null
        }
        val plain = try {
            seal.unwrap(file.readBytes())
        } catch (e: Exception) {
            if (deviceLocked()) throw LedgerLockedException(e) // the device locked during the read
            throw e
        }
        val b = ByteBuffer.wrap(plain)
        if (b.remaining() != RECORD_BYTES || b.get() != VERSION) throw IOException("unlock attempts: not a ledger")
        return AttemptRecord(failures = b.int, boot = b.int, atElapsedMs = b.long)
    }

    override fun write(record: AttemptRecord) {
        val bytes = ByteBuffer.allocate(RECORD_BYTES).put(VERSION)
            .putInt(record.failures).putInt(record.boot).putLong(record.atElapsedMs).array()
        if (deviceLocked()) throw LedgerLockedException()
        dir.mkdirs()
        seal.rotate()
        sealed.writeAtomically(file, seal.wrap(bytes))
    }

    companion object {
        const val FILE_NAME = "unlock_attempts.bin"
        private const val VERSION: Byte = 1
        private const val RECORD_BYTES = 1 + 4 + 4 + 8
    }
}
