package app.airnox.vault.crypto

import javax.crypto.SecretKey

/** How every hardware envelope reads the keystore key its documents are sealed under ([HardwareKekEnvelope],
 * [app.airnox.vault.wallet.SwksHardwareEnvelope]). */
internal object KeystoreKeyReads {
    const val READS = 3
    const val PAUSE_MS = 500L

    /** The key from [read], re-read up to [READS] times with a [pause] of [PAUSE_MS] between reads while it answers
     * null; null when every read misses. */
    fun readOrNull(read: () -> SecretKey?, pause: (Long) -> Unit): SecretKey? {
        repeat(READS) { n ->
            if (n > 0) pause(PAUSE_MS)
            read()?.let { return it }
        }
        return null
    }

    /** The key [read] finds by [readOrNull]'s rule; when every read misses, a new key from [generate] only if
     * [hasSealed] answers false, else null: a null read never proves there is no key to keep. [hasSealed] is asked
     * only after every read missed. */
    fun keyOrNew(read: () -> SecretKey?, pause: (Long) -> Unit, hasSealed: () -> Boolean, generate: () -> SecretKey): SecretKey? {
        readOrNull(read, pause)?.let { return it }
        if (hasSealed()) return null
        return generate()
    }
}
