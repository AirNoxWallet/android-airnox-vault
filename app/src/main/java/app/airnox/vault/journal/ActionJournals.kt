package app.airnox.vault.journal

import app.airnox.vault.crypto.JournalEnvelope
import app.airnox.vault.crypto.KdfCalibration
import java.io.File

/** The process's [ActionJournal] over `filesDir/journal`, with the device's native key and Keystore envelope, and
 * the stored size [capacity] (null for none) it reads at each unlock. */
object ActionJournals {
    const val DIR = "journal"

    @Volatile
    var journal: ActionJournal? = null
        private set

    @Synchronized
    fun attach(filesDir: File, capacity: () -> Int? = { null }) {
        if (journal != null) return
        val dir = File(filesDir, DIR)
        val envelope = JournalEnvelope(dir)
        val keyFile = JournalKeyFile(dir, envelope, JournalKeyHolder) { KdfCalibration.forThisDevice() }
        journal = ActionJournal(dir, JournalKeyHolder, keyFile, envelope, capacity)
    }
}
