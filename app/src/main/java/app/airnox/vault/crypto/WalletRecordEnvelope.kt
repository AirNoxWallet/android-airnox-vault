package app.airnox.vault.crypto

import app.airnox.vault.wallet.FileWalletVault
import java.io.File

/** The at-rest seal of a wallet's record: its display name, seed mode and cold flag. Not under the password,
 * because the list is read at start, before any password. */
class WalletRecordEnvelope(dir: File) : HardwareKekEnvelope(
    alias = "airnox.wallet.record.kek",
    label = "wallet-record",
    sealedOnDisk = { FileWalletVault.holdsSealed(dir) },
)
