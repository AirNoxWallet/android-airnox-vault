package app.airnox.vault.crypto

import app.airnox.vault.journal.ActionJournal
import java.io.File

/** The device-bound seal of the action journal's files: the outer wrap of `journal/key.bin` (whose inner frame is
 * already sealed under the app password) and the only seal of `journal/pending.bin`, the entries recorded while
 * the journal key is not held. */
class JournalEnvelope(dir: File) : HardwareKekEnvelope(
    alias = "airnox.journal.kek",
    label = "journal",
    sealedOnDisk = { ActionJournal.holdsSealed(dir) },
)
