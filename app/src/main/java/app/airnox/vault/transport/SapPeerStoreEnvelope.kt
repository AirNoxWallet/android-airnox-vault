package app.airnox.vault.transport

import app.airnox.vault.crypto.HardwareKekEnvelope
import java.io.File

/** The at-rest seal of the peer store. The document is public, so the seal is for integrity, authenticity and
 * device binding. No user authentication, because the replay floor is written on every accepted request. */
class SapPeerStoreEnvelope(dir: File) : HardwareKekEnvelope(
    alias = "airnox.sap.peerstore.kek",
    label = "peer-store",
    sealedOnDisk = { DiskSapPeerStoreRepository.holdsSealed(dir) },
)
