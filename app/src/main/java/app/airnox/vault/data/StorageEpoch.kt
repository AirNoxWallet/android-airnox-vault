package app.airnox.vault.data

import app.airnox.vault.crypto.SealedDocumentFile
import app.airnox.vault.journal.ActionRecords
import app.airnox.vault.journal.JournalSink
import app.airnox.vault.journal.recordQuietly
import app.airnox.vault.wallet.FileWalletVault
import java.io.File
import java.io.IOException
import java.nio.file.Files

/** The version of the app's stored files, checked at start before any store is attached. Another version wipes
 * them; a wipe that cannot finish writes no marker, so it runs again. */
object StorageEpoch {
    const val CURRENT = 2
    const val FILE_NAME = "storage_epoch"

    /** The directories whose format an epoch may change, under filesDir. */
    private val FORMAT_DIRS = listOf("vault", "sap", "meta", "contacts", "journal")
    private const val VAULT_DIR = "vault"

    /** Bring [filesDir] to [CURRENT]. Returns whether it is there: false when the marker could not be read, the
     * wipe left something behind or the marker could not be written, and then the caller must not let anything new
     * be stored, because the next start may wipe it. */
    fun ensure(filesDir: File): Boolean = bring(filesDir).ok

    /** [ensure], then the action journal: [attach] binds it over what the epoch left, and a reset that deleted
     * anything is recorded in it as its first entry (it waits for the next unlock, sealed by the device). Returns
     * what [ensure] would; when false nothing is attached, as the app must not go on. */
    fun ensureThenJournal(
        filesDir: File,
        clock: () -> Long = System::currentTimeMillis,
        attach: (File) -> JournalSink?,
    ): Boolean {
        val result = bring(filesDir)
        if (!result.ok) return false
        val journal = attach(filesDir)
        result.reset?.let { r ->
            recordQuietly({ journal }) { ActionRecords.storageReset(clock(), r.found, CURRENT.toLong(), r.wallets) }
        }
        return true
    }

    // What a wipe found: the epoch it read (0 for none), and how many wallets the vault held.
    private class Reset(val found: Long, val wallets: Int)

    private class Brought(val ok: Boolean, val reset: Reset?)

    private fun bring(filesDir: File): Brought {
        val marker = File(filesDir, FILE_NAME)
        // Only a proven absence is "from before the epochs": a failed stat answers neither, and deletes nothing.
        val found = when {
            Files.notExists(marker.toPath()) -> null
            !Files.exists(marker.toPath()) -> return Brought(false, null)
            else -> try {
                marker.readText().trim()
            } catch (e: IOException) {
                return Brought(false, null) // "could not tell" is not "from before the epochs": nothing is deleted
            }
        }
        if (found == CURRENT.toString()) return Brought(true, null)
        val present = FORMAT_DIRS.map { File(filesDir, it) }.filter { it.exists() }
        val wallets = File(filesDir, VAULT_DIR).listFiles { f -> f.isFile && f.name.endsWith(FileWalletVault.SWKS_EXT) }
            ?.size ?: 0
        val wiped = FORMAT_DIRS.map { File(filesDir, it).deleteRecursively() }.all { it }
        if (!wiped) return Brought(false, null)
        return try {
            SealedDocumentFile("storage epoch").writeAtomically(marker, CURRENT.toString().toByteArray(Charsets.US_ASCII))
            Brought(true, if (present.isEmpty()) null else Reset(found?.toLongOrNull() ?: 0L, wallets))
        } catch (e: IOException) {
            Brought(false, null)
        }
    }
}
