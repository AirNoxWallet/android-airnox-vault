package app.airnox.vault.crypto

import java.security.MessageDigest

/** The fingerprint of a 32-byte X25519 static public key: SHA-256(static)[:16] as lowercase hex. Display and index
 * only, never an authorization input: a 128-bit fingerprint can be collided, so authorization uses the full
 * static. */
object SapFingerprint {
    /** SHA-256([publicKey])[:16] as lowercase hex (32 chars). */
    fun of(publicKey: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(publicKey)
        return buildString(PEER_ID_BYTES * 2) {
            for (i in 0 until PEER_ID_BYTES) append("%02x".format(digest[i]))
        }
    }

    private const val PEER_ID_BYTES = 16 // SHA-256(static)[:16] — the 128-bit fingerprint
}
