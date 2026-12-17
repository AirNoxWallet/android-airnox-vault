package app.airnox.vault.crypto

/** The hardware key is unusable for a reason that is not data corruption: the device is locked, the key is missing
 * or invalidated, or there is no secure hardware. The caller must retry and must not archive the document. */
class HardwareEnvelopeLockedException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** A device-bound, hardware-backed seal for a small document under a non-exportable key. The seed's envelope
 * ([app.airnox.vault.wallet.SwksHardwareEnvelope]) is stricter: it also needs the user's authentication. */
interface HardwareEnvelope {
    /** Seal [plaintext] into `version(1) || iv(12) || ct||tag`. */
    fun wrap(plaintext: ByteArray): ByteArray

    /** Open a [wrapped] blob back to the plaintext. */
    fun unwrap(wrapped: ByteArray): ByteArray
}
