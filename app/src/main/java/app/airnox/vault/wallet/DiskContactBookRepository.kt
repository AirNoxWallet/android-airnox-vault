package app.airnox.vault.wallet

import app.airnox.vault.crypto.HardwareEnvelope
import app.airnox.vault.crypto.SealedDocumentFile
import app.airnox.vault.crypto.holdsDocument
import java.io.File
import javax.crypto.AEADBadTagException
import javax.crypto.BadPaddingException

/** The store of one wallet's contact book, one sealed document per wallet. [load] returns null for an absent
 * document and throws on a corrupt one. */
interface ContactBookRepository {
    /** The persisted book for [walletId], or null when none has been written. The caller must close it. */
    fun load(walletId: String): NativeContactBook?

    /** Seal and persist the whole [book] for [walletId] atomically. Throws on a write or seal failure. */
    fun save(walletId: String, book: NativeContactBook)

    /** Archive [walletId]'s document iff it is genuinely corrupt. Returns whether an archive happened. */
    fun quarantineIfCorrupt(walletId: String): Boolean

    /** Remove [walletId]'s document and every archive of it: the wallet-deletion path. Throws when one stays. */
    fun wipe(walletId: String)
}

/** File-backed [ContactBookRepository]: the document sealed by [envelope] (the real
 * [app.airnox.vault.crypto.ContactBookEnvelope] on the device; a software seal in tests), written atomically and
 * owner-only under `<dir>/contacts/<walletId>.bin`. */
class DiskContactBookRepository(
    dir: File,
    private val envelope: HardwareEnvelope,
) : ContactBookRepository {

    private val bookDir = File(dir, DIR_NAME)
    private val sealed = SealedDocumentFile("contacts")

    // The wallet id becomes a path: checked first, so a wiring fault can never write outside the directory.
    private fun fileFor(walletId: String): File {
        val hex = walletId.all { it in '0'..'9' || it in 'a'..'f' }
        require(walletId.isNotEmpty() && walletId.length <= MAX_ID && hex) { "wallet id must be lowercase hex" }
        return File(bookDir, walletId + BOOK_EXT)
    }

    override fun load(walletId: String): NativeContactBook? {
        val f = fileFor(walletId)
        if (!f.isFile) return null
        // A locked envelope propagates (retry); a failed tag or a malformed envelope or document is the corrupt signal.
        return NativeContactBook.open(walletId, envelope.unwrap(f.readBytes()))
    }

    override fun save(walletId: String, book: NativeContactBook) {
        val f = fileFor(walletId)
        bookDir.mkdirs()
        sealed.writeAtomically(f, envelope.wrap(book.serialize()))
    }

    override fun quarantineIfCorrupt(walletId: String): Boolean {
        val f = fileFor(walletId)
        // Corrupt BY EXCLUSION: only the three proven failures archive; a locked envelope, an I/O fault or anything
        // unknown is a retry, because an archive takes the user's own entries out of reach.
        return try {
            load(walletId)?.close()
            false
        } catch (e: AEADBadTagException) {
            sealed.archiveCorrupt(f)
        } catch (e: BadPaddingException) {
            sealed.archiveCorrupt(f)
        } catch (e: IllegalArgumentException) {
            sealed.archiveCorrupt(f)
        }
    }

    override fun wipe(walletId: String) {
        val f = fileFor(walletId)
        // The document AND its `.corrupt-*` archives: each is an older copy of the same book.
        if (!sealed.sweepResidue(bookDir, f.name)) {
            throw java.io.IOException("contacts: could not fully remove $walletId")
        }
    }

    companion object {
        /** The contact books live in their own directory under the config root. */
        const val DIR_NAME = "contacts"
        private const val BOOK_EXT = ".bin"

        /** Whether the config root [dir] holds a contact book: what [app.airnox.vault.crypto.ContactBookEnvelope]
         * seals. */
        fun holdsSealed(dir: File): Boolean = holdsDocument(File(dir, DIR_NAME)) { it.endsWith(BOOK_EXT) }

        /** A wi: is a 16-hex-character fingerprint; the bound is a sanity floor, not a format claim. */
        private const val MAX_ID = 64
    }
}
