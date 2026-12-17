package app.airnox.vault.journal

import app.airnox.vault.crypto.HardwareEnvelope
import app.airnox.vault.crypto.HardwareEnvelopeLockedException
import app.airnox.vault.crypto.KdfMemoryException
import app.airnox.vault.crypto.SealedDocumentFile
import app.airnox.vault.crypto.SeedKeystore
import java.io.File
import java.io.IOException
import javax.crypto.AEADBadTagException
import javax.crypto.BadPaddingException

/** What [JournalKeyFile.open] did. */
enum class JournalKeyOutcome {
    /** The key in `key.bin` is held. */
    OPENED,

    /** There was no journal: a new key is held and written. */
    CREATED,

    /** The old key could not be opened by anyone: it and every segment are set aside unread, a new key is held. */
    RESTARTED,

    /** The Keystore KEK is unusable now (the phone locked, a keystore fault): nothing deleted, retry later. */
    LOCKED,

    /** Argon2id had no memory, or a write failed: nothing deleted, retry later. */
    FAILED,

    /** A lock came during the open: nothing is held. */
    OVERTAKEN,
}

/** `journal/key.bin`: the journal key sealed under the app password inside the device-bound [envelope]. A key
 * nobody can open is set aside as `.corrupt-*` together with its segments, and a new journal starts. */
class JournalKeyFile(
    private val dir: File,
    private val envelope: HardwareEnvelope,
    private val key: JournalKey,
    private val cost: () -> SeedKeystore.KdfCost,
) {
    private val files = SealedDocumentFile("journal key")
    private val file: File get() = File(dir, FILE_NAME)

    fun open(password: CharArray): JournalKeyOutcome {
        val generation = key.generation()
        if (!file.isFile) return create(password, generation, restart = segmentsPresent())
        val frame = try {
            envelope.unwrap(file.readBytes())
        } catch (e: HardwareEnvelopeLockedException) {
            return JournalKeyOutcome.LOCKED
        } catch (e: AEADBadTagException) {
            return create(password, generation, restart = true)
        } catch (e: BadPaddingException) {
            return create(password, generation, restart = true)
        } catch (e: IllegalArgumentException) {
            return create(password, generation, restart = true)
        } catch (e: IOException) {
            return JournalKeyOutcome.FAILED
        }
        val opened = try {
            key.open(password, frame, generation)
        } finally {
            frame.fill(0)
        }
        return when (opened) {
            JournalKeyOpen.OPENED -> JournalKeyOutcome.OPENED
            JournalKeyOpen.OVERTAKEN -> JournalKeyOutcome.OVERTAKEN
            JournalKeyOpen.OUT_OF_MEMORY -> JournalKeyOutcome.FAILED
            JournalKeyOpen.WRONG_PASSWORD, JournalKeyOpen.COST_OUT_OF_BOUNDS, JournalKeyOpen.MALFORMED,
            JournalKeyOpen.NOT_A_JOURNAL_KEY -> create(password, generation, restart = true)
        }
    }

    /** Re-seal the held key under [password] into `key.bin` (a change of the app password). */
    fun reseal(password: CharArray) {
        files.writeAtomically(file, envelope.wrap(key.reseal(password, cost())))
    }

    // A new key: the old file and every segment are set aside first when [restart], so a crash part-way leaves no
    // key that a later open would pair with the old segments.
    private fun create(password: CharArray, generation: Long, restart: Boolean): JournalKeyOutcome {
        if (restart && !setAsideJournal()) return JournalKeyOutcome.FAILED
        return try {
            dir.mkdirs()
            files.writeAtomically(file, envelope.wrap(key.create(password, cost())))
            when {
                !key.commit(generation) -> JournalKeyOutcome.OVERTAKEN
                restart -> JournalKeyOutcome.RESTARTED
                else -> JournalKeyOutcome.CREATED
            }
        } catch (e: HardwareEnvelopeLockedException) {
            JournalKeyOutcome.LOCKED
        } catch (e: KdfMemoryException) {
            JournalKeyOutcome.FAILED
        } catch (e: IOException) {
            JournalKeyOutcome.FAILED
        }
    }

    // The key first, then each segment, renamed `.corrupt-<stamp>` (kept, never read again); false when one stayed.
    private fun setAsideJournal(): Boolean {
        if (file.isFile && !files.archiveCorrupt(file)) return false
        return liveSegments().map { files.archiveCorrupt(it) }.all { it }
    }

    private fun segmentsPresent(): Boolean = liveSegments().isNotEmpty()

    private fun liveSegments(): List<File> =
        (dir.listFiles() ?: emptyArray()).filter { it.isFile && SEGMENT.matches(it.name) }

    companion object {
        const val FILE_NAME = "key.bin"
        private val SEGMENT = Regex("seg-[0-9a-f]{16}\\.bin")
    }
}
