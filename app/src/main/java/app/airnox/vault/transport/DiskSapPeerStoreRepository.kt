package app.airnox.vault.transport

import app.airnox.vault.crypto.HardwareEnvelope
import app.airnox.vault.crypto.SealedDocumentFile
import app.airnox.vault.crypto.holdsDocument
import java.io.File
import javax.crypto.AEADBadTagException
import javax.crypto.BadPaddingException

/** The store of the paired desktops' rights and replay floors (`peers.bin`). [load] returns null for an absent
 * document and throws on a corrupt one. A locked document is healthy: it passes through and must not be archived. */
interface SapPeerStoreRepository {
    /** The persisted store, or null on first run (absent). The returned store owns a native handle — the caller
     * must [NativePeerStore.close] it. */
    fun load(): NativePeerStore?

    /** Seal + persist the whole [store] atomically. Throws on a write / seal failure (never silent). */
    fun save(store: NativePeerStore)

    /** Persist an EMPTY roster over whatever is there, as [save] persists one: every record is gone once this
     *  returns. Throws on a write / seal failure, the stored roster then standing as it was. */
    fun saveEmpty() = NativePeerStore.open().use { save(it) }

    /** Boot-time health check: archive the document iff it is genuinely corrupt. Returns whether an archive
     *  happened (false = healthy/absent, or the rename failed). Re-throws
     *  [app.airnox.vault.crypto.HardwareEnvelopeLockedException] untouched (locked != corrupt). */
    fun quarantineIfCorrupt(): Boolean
}

/** File-backed [SapPeerStoreRepository]. The envelope is verified before anything is parsed, so a tampered
 * document fails the tag check. */
class DiskSapPeerStoreRepository(
    private val dir: File,
    private val envelope: HardwareEnvelope,
) : SapPeerStoreRepository {

    private val file: File get() = File(dir, FILE_NAME)

    // The file mechanics — atomic write, archive naming — shared with every other sealed document. What is
    // NOT shared is the classification above: this repository archives only on a proven integrity failure.
    private val sealed = SealedDocumentFile("peer store")

    override fun load(): NativePeerStore? {
        val f = file
        if (!f.isFile) return null // absent -> first run (no paired peers yet)
        val wrapped = f.readBytes()
        // Unwrap FIRST (decrypt-then-parse). HardwareEnvelopeLockedException propagates (retry, not corrupt);
        // AEADBadTagException / IllegalArgumentException propagate as the corrupt signal.
        val plaintext = envelope.unwrap(wrapped)
        // Strict parse of the DECRYPTED, AUTHENTICATED document; a malformed / wrong-version one throws
        // IllegalArgumentException -> also the corrupt signal.
        return NativePeerStore.open(plaintext)
    }

    override fun save(store: NativePeerStore) {
        dir.mkdirs()
        val wrapped = envelope.wrap(store.serialize())
        sealed.writeAtomically(file, wrapped)
    }

    override fun quarantineIfCorrupt(): Boolean {
        try {
            load()?.close() // absent (null) or a clean unwrap+parse = healthy
            return false
        } catch (e: AEADBadTagException) {
            return sealed.archiveCorrupt(file) // tampered / truncated ciphertext — a proven integrity failure
        } catch (e: BadPaddingException) {
            return sealed.archiveCorrupt(file) // a non-AEAD integrity failure — still proven corrupt
        } catch (e: IllegalArgumentException) {
            return sealed.archiveCorrupt(file) // malformed envelope (bad version / short) or malformed native document
        } catch (e: Exception) {
            // Only a proven corrupt document is archived. Anything else is passed on and retried: archiving drops
            // every grant and replay floor and forces a new pairing.
            throw e
        }
    }

    companion object {
        /** The single app-wide sealed peer store at the config root. */
        const val FILE_NAME = "peers.bin"

        /** Whether [dir] holds the peer store: what [SapPeerStoreEnvelope] seals. */
        fun holdsSealed(dir: File): Boolean = holdsDocument(dir) { it == FILE_NAME }
    }
}
