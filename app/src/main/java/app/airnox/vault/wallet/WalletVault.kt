package app.airnox.vault.wallet

import app.airnox.vault.crypto.HardwareEnvelope
import app.airnox.vault.crypto.SealedDocumentFile
import app.airnox.vault.crypto.holdsDocument
import java.io.File
import javax.crypto.AEADBadTagException
import javax.crypto.BadPaddingException

/** A wallet's durable registry record. The sealed seed itself is stored separately, keyed by [id]. A [cold] wallet
 * stays sealed at the app unlock and opens only by its own Unlock. */
data class VaultEntry(val id: String, val name: String, val seedModeLabel: String, val cold: Boolean = false)

/** A wallet id (the derived `wi:`) is lowercase hex and is used directly as a filename stem, so every path built
 * from it is guarded by this predicate: an id with a separator, dot, or `..` can never escape the vault directory. */
private fun isValidWalletId(id: String): Boolean =
    id.isNotEmpty() && id.length <= 64 && id.all { it in '0'..'9' || it in 'a'..'f' }

/** The durable wallet store: each wallet is an encrypted seed frame and its sealed record. It never opens a seed;
 * it only stores what the native keystore sealed. */
interface WalletVault {
    /** Registry entries in creation order. Throws when the records cannot be read now (a locked device key). */
    fun entries(): List<VaultEntry>

    /** Persist a sealed wallet under its derived wallet id [id] (the `wi:`), writing the frame +
     * metadata, and return its record. Re-adding the same [id] (same wallet) overwrites in place. */
    fun add(id: String, name: String, seedModeLabel: String, sealedSeed: ByteArray, cold: Boolean = false): VaultEntry

    /** Renames a wallet; null when [id] is unknown. Only the record is rewritten, never the sealed seed. */
    fun rename(id: String, name: String): VaultEntry?

    /** Mark a wallet cold or hot, returning its updated record or null when [id] is unknown. Like [rename], the
     * metadata only: the sealed frame, and so the creation order, is not touched. */
    fun setCold(id: String, cold: Boolean): VaultEntry?

    /** Remove a wallet's frame + metadata. No-op if unknown. */
    fun remove(id: String)

    /** The sealed SWKS frame for [id], or null if unknown. */
    fun sealedSeed(id: String): ByteArray?
}

/** File-backed [WalletVault]: `<id>.swks` is the sealed frame and `<id>.meta` the record sealed by [records]. Both
 * are written atomically. A record without the flag reads hot. */
class FileWalletVault(private val dir: File, private val records: HardwareEnvelope) : WalletVault {
    private val files = SealedDocumentFile("wallet vault")

    init {
        dir.mkdirs()
    }

    override fun entries(): List<VaultEntry> =
        (dir.listFiles { f -> f.isFile && f.name.endsWith(SWKS_EXT) } ?: emptyArray())
            .sortedBy { it.lastModified() }
            .mapNotNull { frame -> readRecord(frame.name.removeSuffix(SWKS_EXT)) }

    override fun add(id: String, name: String, seedModeLabel: String, sealedSeed: ByteArray, cold: Boolean): VaultEntry {
        // The id is the derived wallet_id (`wi:`, lowercase hex). Guard it as a filename so a malformed id
        // can never escape [dir] (no path separators / traversal); fail closed rather than write outside.
        require(isValidWalletId(id)) { "wallet vault: invalid wallet id" }
        require(seedModeLabel.isNotEmpty() && '\n' !in seedModeLabel) { "wallet vault: invalid seed-mode label" }
        val entry = VaultEntry(id, name, seedModeLabel, cold)
        val record = seal(entry) // first: a record that cannot be sealed leaves nothing written
        val frame = File(dir, id + SWKS_EXT)
        val frameExisted = frame.exists() // re-add of an existing wallet: do not delete its frame on rollback
        files.writeAtomically(frame, sealedSeed)
        try {
            files.writeAtomically(File(dir, id + META_EXT), record)
        } catch (e: Exception) {
            // Roll back a NEWLY orphaned frame; never destroy a pre-existing wallet's frame on a record fault.
            if (!frameExisted) frame.delete()
            throw e
        }
        return entry
    }

    override fun rename(id: String, name: String): VaultEntry? {
        if (!isValidWalletId(id)) return null // unknown/malformed id -> nothing to rename (fail-closed)
        // The seed-mode label is NOT the caller's to change: it describes the seed, which a rename does not touch.
        // It is read back from the record, so a caller cannot relabel a 24-word wallet as a 12-word one.
        val renamed = readRecord(id)?.copy(name = name) ?: return null
        files.writeAtomically(File(dir, id + META_EXT), seal(renamed))
        return renamed
    }

    override fun setCold(id: String, cold: Boolean): VaultEntry? {
        if (!isValidWalletId(id)) return null
        val marked = readRecord(id)?.copy(cold = cold) ?: return null
        files.writeAtomically(File(dir, id + META_EXT), seal(marked))
        return marked
    }

    override fun remove(id: String) {
        if (!isValidWalletId(id)) return // unknown/malformed id -> nothing to remove (fail-closed, no throw)
        // Both files' leftovers (an interrupted write's temporary, an archived copy) first, then the FRAME, then the
        // record: a leftover or a frame that stays keeps the frame and its record, so the wallet stays listed, after a
        // restart too, and the remove can be tried again, rather than a sealed seed no list names.
        val gone = files.sweepLeftovers(dir, id + SWKS_EXT) && files.sweepLeftovers(dir, id + META_EXT) &&
            files.sweepResidue(dir, id + SWKS_EXT) && files.sweepResidue(dir, id + META_EXT)
        if (!gone) throw java.io.IOException("wallet vault: could not remove wallet $id")
    }

    override fun sealedSeed(id: String): ByteArray? {
        if (!isValidWalletId(id)) return null // unknown/malformed id -> no such sealed seed
        return File(dir, id + SWKS_EXT).let { if (it.isFile) it.readBytes() else null }
    }

    private fun seal(entry: VaultEntry): ByteArray =
        records.wrap(
            "$RECORD_V2${entry.id}\n${entry.seedModeLabel}\n${if (entry.cold) COLD else HOT}\n${entry.name}"
                .toByteArray(Charsets.UTF_8),
        )

    /** [id]'s record, or null when it is absent or does not open as [id]'s. A locked envelope throws. */
    private fun readRecord(id: String): VaultEntry? {
        val f = File(dir, id + META_EXT)
        if (!f.isFile) return null
        val text = try {
            String(records.unwrap(f.readBytes()), Charsets.UTF_8)
        } catch (e: AEADBadTagException) {
            return null
        } catch (e: BadPaddingException) {
            return null
        } catch (e: IllegalArgumentException) {
            return null
        }
        // A record with the flag has one line more before the name; the name is the rest, whatever it holds.
        val flagged = text.startsWith(RECORD_V2)
        val fields = if (flagged) 4 else 3
        val parts = (if (flagged) text.substring(RECORD_V2.length) else text).split('\n', limit = fields)
        if (parts.size != fields || parts[0] != id || parts[1].isEmpty()) return null
        val cold = if (!flagged) false else when (parts[2]) {
            HOT -> false
            COLD -> true
            else -> return null
        }
        return VaultEntry(id, parts.last(), parts[1], cold)
    }

    internal companion object {
        /** Whether [dir] holds a wallet record: what [app.airnox.vault.crypto.WalletRecordEnvelope] seals. */
        fun holdsSealed(dir: File): Boolean = holdsDocument(dir) { it.endsWith(META_EXT) }

        /** A sealed seed's file: one per wallet, which is how a storage reset counts the wallets it removed. */
        const val SWKS_EXT = ".swks"
        private const val META_EXT = ".meta"
        private const val RECORD_V2 = "v2\n"
        private const val HOT = "hot"
        private const val COLD = "cold"
    }
}
