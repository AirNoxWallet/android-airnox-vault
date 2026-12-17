package app.airnox.vault.crypto

import app.airnox.vault.wallet.DiskContactBookRepository
import java.io.File

/** The at-rest seal of a wallet's CONTACT BOOK document (the canonical `{ entries }` bytes):
 * `AndroidKeystore_AES256GCM(document)`. It holds no key material, but it is who the user pays, by name, with
 * their notes: sealed for confidentiality first, then integrity and device binding, as the address metadata is. */
class ContactBookEnvelope(dir: File) : HardwareKekEnvelope(
    alias = "airnox.contacts.kek",
    label = "contacts",
    sealedOnDisk = { DiskContactBookRepository.holdsSealed(dir) },
)
