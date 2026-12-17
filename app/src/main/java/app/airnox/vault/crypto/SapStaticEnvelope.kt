package app.airnox.vault.crypto

import java.io.File

/** The outer device-binding seal of the device's identity. The X25519 private key is generated, sealed and opened
 * in native code and never reaches Kotlin: only its password-sealed frame crosses this boundary. */
class SapStaticEnvelope(dir: File) : HardwareKekEnvelope(
    alias = "airnox.sap.static.kek",
    label = "sap-static",
    sealedOnDisk = { DiskSapStaticRepository.holdsSealed(dir) },
)
