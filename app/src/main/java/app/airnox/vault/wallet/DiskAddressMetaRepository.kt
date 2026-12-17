package app.airnox.vault.wallet

import app.airnox.vault.crypto.HardwareEnvelope
import app.airnox.vault.crypto.SealedDocumentFile
import app.airnox.vault.crypto.holdsDocument
import java.io.File
import javax.crypto.AEADBadTagException
import javax.crypto.BadPaddingException

/** The store of one wallet's address book. [load] returns null for an absent document and throws on a corrupt one.
 * A locked document is healthy and must not be archived. */
interface AddressMetaRepository {
    /** The persisted document for [walletId] — the authenticated plaintext, the core's `address_book` JSON — or
     * null when none has been written. Throws as [load] does (locked, corrupt, I/O). */
    fun loadDocument(walletId: String): ByteArray?

    /** The persisted book for [walletId], or null when none has been written. The returned book owns a native
     * handle — the caller must [NativeAddressBook.close] it. */
    fun load(walletId: String): NativeAddressBook?

    /** Seal and persist the whole [book] for [walletId] atomically. Throws on a write or seal failure. */
    fun save(walletId: String, book: NativeAddressBook)

    /** Archive [walletId]'s document iff it is genuinely corrupt. Returns whether an archive happened. */
    fun quarantineIfCorrupt(walletId: String): Boolean

    /** Remove [walletId]'s document and every trace of it — the wallet-deletion path. */
    fun wipe(walletId: String)
}

/** File-backed [AddressMetaRepository]. The envelope is verified before anything is parsed, so a tampered document
 * fails the tag check. */
class DiskAddressMetaRepository(
    dir: File,
    private val envelope: HardwareEnvelope,
) : AddressMetaRepository {

    private val metaDir = File(dir, DIR_NAME)
    private val sealed = SealedDocumentFile("address meta")

    /** The wallet id is part of a path, so it is checked before it becomes one. */
    private fun fileFor(walletId: String): File {
        require(walletId.isNotEmpty() && walletId.length <= MAX_ID && walletId.all { it in '0'..'9' || it in 'a'..'f' }) {
            "wallet id must be lowercase hex"
        }
        return File(metaDir, walletId + DOCUMENT_EXT)
    }

    override fun loadDocument(walletId: String): ByteArray? {
        val f = fileFor(walletId)
        if (!f.isFile) return null // absent -> this wallet's metadata has never been written
        // Unwrap FIRST (decrypt-then-parse). HardwareEnvelopeLockedException propagates (retry, not corrupt);
        // AEADBadTagException / IllegalArgumentException propagate as the corrupt signal.
        return envelope.unwrap(f.readBytes())
    }

    override fun load(walletId: String): NativeAddressBook? {
        val plaintext = loadDocument(walletId) ?: return null
        // Strict parse of the DECRYPTED, AUTHENTICATED document; a malformed one — including a URN carrying
        // no wi:, which is a book from a foreign or pre-identity build — throws IllegalArgumentException.
        return NativeAddressBook.open(plaintext)
    }

    override fun save(walletId: String, book: NativeAddressBook) {
        val f = fileFor(walletId)
        metaDir.mkdirs()
        sealed.writeAtomically(f, envelope.wrap(book.serialize()))
    }

    override fun quarantineIfCorrupt(walletId: String): Boolean {
        val f = fileFor(walletId)
        try {
            load(walletId)?.close() // absent (null) or a clean unwrap+parse = healthy
            return false
        } catch (e: AEADBadTagException) {
            return sealed.archiveCorrupt(f) // tampered / truncated ciphertext — a proven integrity failure
        } catch (e: BadPaddingException) {
            return sealed.archiveCorrupt(f) // a non-AEAD integrity failure — still proven corrupt
        } catch (e: IllegalArgumentException) {
            return sealed.archiveCorrupt(f) // a malformed envelope or a malformed native document
        } catch (e: Exception) {
            // Only a proven corrupt document is archived; a locked envelope or a transient fault is passed on. These
            // are the user's own labels, and they cannot be derived again.
            throw e
        }
    }

    override fun wipe(walletId: String) {
        val f = fileFor(walletId)
        // The document AND its residue: every `.corrupt-*` archive is an OLD copy of the same address book,
        // so a delete that left them would leave the deleted wallet's addresses readable on the device.
        if (!sealed.sweepResidue(metaDir, f.name)) {
            throw java.io.IOException("address meta: could not fully remove $walletId")
        }
    }

    companion object {
        /** The per-wallet metadata lives in its own directory under the config root. */
        const val DIR_NAME = "meta"
        private const val DOCUMENT_EXT = ".bin"

        /** Whether the config root [dir] holds an address-metadata document: what
         * [app.airnox.vault.crypto.AddressMetaEnvelope] seals. */
        fun holdsSealed(dir: File): Boolean = holdsDocument(File(dir, DIR_NAME)) { it.endsWith(DOCUMENT_EXT) }

        /** A wi: is a 16-hex-character fingerprint; the bound is a sanity floor, not a format claim. */
        private const val MAX_ID = 64
    }
}
