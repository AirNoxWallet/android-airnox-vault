package app.airnox.vault.crypto

import app.airnox.vault.wallet.DiskAddressMetaRepository
import java.io.File

/** The at-rest seal of a wallet's address book. It holds no key material, but it names every address the wallet
 * uses, so it is sealed for confidentiality, and a tampered document fails instead of moving a label to another
 * address. */
class AddressMetaEnvelope(dir: File) : HardwareKekEnvelope(
    alias = "airnox.meta.kek",
    label = "address-meta",
    sealedOnDisk = { DiskAddressMetaRepository.holdsSealed(dir) },
)
