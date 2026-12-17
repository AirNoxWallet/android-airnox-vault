package app.airnox.vault.journal

import app.airnox.vault.crypto.SealedDocumentFile
import java.io.File
import java.nio.ByteBuffer
import javax.crypto.AEADBadTagException
import javax.crypto.BadPaddingException

/** The seal under the journal key. [open] throws [AEADBadTagException] or [IllegalArgumentException] on bytes that
 * are not a sealing of this place under this key, and [JournalKeyUnavailableException] when the key is not held:
 * the store retries the latter, never archives it. */
interface JournalCipher {
    fun seal(aad: ByteArray, plaintext: ByteArray): ByteArray
    fun open(aad: ByteArray, sealed: ByteArray): ByteArray
}

/** The journal key is not held now (the app is locked, or its open has not finished). */
class JournalKeyUnavailableException(message: String) : Exception(message)

/** A page of entries, newest first; [before] continues the list, null at its end. */
data class JournalPage(val entries: List<JournalEntry>, val before: Long?, val unreadable: Int)

/** The journal on disk: `seg-<first seq, 16 hex>.bin` under [dir], each one segment of at most
 * [JournalCodec.SEGMENT_ENTRIES] entries sealed by [cipher] over its own place. Holds the newest segment's entries
 * between appends; [forget] drops them (the relock). */
class SegmentedJournalStore(private val dir: File, private val cipher: JournalCipher) {
    private val files = SealedDocumentFile("action journal")
    private var newest: Pair<Long, MutableList<JournalEntry>>? = null

    init {
        dir.mkdirs()
    }

    /** Append [record] as the next entry and return it, keeping at least [capacity] entries. Throws
     * [JournalKeyUnavailableException] when the key is not held, an IOException when the write failed; nothing is
     * then written and the next seq is unchanged. */
    fun append(record: JournalRecord, capacity: Int): JournalEntry {
        require(capacity >= JournalCodec.SEGMENT_ENTRIES) { "journal: capacity $capacity" }
        val (first, entries) = newestSegment()
        val full = entries.size >= JournalCodec.SEGMENT_ENTRIES
        val segmentFirst = if (full) first + entries.size else first
        val seq = segmentFirst + if (full) 0 else entries.size
        val entry = JournalEntry(seq, record)
        val next = if (full) listOf(entry) else entries + entry
        val plain = JournalCodec.encodeSegment(segmentFirst, next)
        files.writeAtomically(fileOf(segmentFirst), cipher.seal(aadOf(segmentFirst), plain))
        newest = segmentFirst to next.toMutableList()
        trim(capacity)
        return entry
    }

    /** Up to [limit] entries that pass [filter], newest first, older than [before] (from the newest when null). */
    fun page(before: Long?, limit: Int, filter: (JournalEntry) -> Boolean = { true }): JournalPage {
        val out = ArrayList<JournalEntry>(limit)
        var unreadable = 0
        val segments = segmentFirsts().filter { before == null || it < before }.sortedDescending()
        for (first in segments) {
            val held = newest?.takeIf { it.first == first }?.second
            val entries = held ?: try {
                read(first)
            } catch (e: JournalNewerFormatException) {
                null
            }
            if (entries == null) {
                unreadable++
                continue
            }
            for (e in entries.asReversed()) {
                if (before != null && e.seq >= before) continue
                if (filter(e)) out += e
                if (out.size == limit) return JournalPage(out, e.seq, unreadable)
            }
        }
        return JournalPage(out, null, unreadable)
    }

    /** Drop the newest segment's entries held between appends. */
    fun forget() {
        newest = null
    }

    /** Delete the oldest segments while the others still hold [capacity] entries. */
    fun trim(capacity: Int) {
        doomed(capacity).forEach { (first, _) -> files.sweepResidue(dir, fileOf(first).name) }
    }

    /** How many entries [trim] at [capacity] would delete now: the entries of each segment it would sweep, at most
     * [JournalCodec.SEGMENT_ENTRIES] each. */
    fun removable(capacity: Int): Long = doomed(capacity).sumOf { (_, held) -> held }

    /** The smallest capacity [trim] deletes nothing at, now and after [appends] more entries; 0 while there is at
     * most one segment and nothing more is appended. */
    fun keepsAllFrom(appends: Long = 0): Long {
        val firsts = segmentFirsts().sorted()
        val next = nextSeq(firsts) + appends
        // the second segment's first entry: the appends open it when there is none yet
        val second = firsts.getOrNull(1)
            ?: if (appends == 0L) return 0L else (firsts.firstOrNull() ?: nextSeq(firsts)) + JournalCodec.SEGMENT_ENTRIES
        return (next - second + 1).coerceAtLeast(0L)
    }

    // The oldest segments the others still hold [capacity] entries without, each with the entries it holds.
    private fun doomed(capacity: Int): List<Pair<Long, Long>> {
        val firsts = segmentFirsts().sorted()
        val next = nextSeq(firsts)
        val out = ArrayList<Pair<Long, Long>>()
        var i = 0
        while (i < firsts.size - 1 && next - firsts[i + 1] >= capacity) {
            out += firsts[i] to minOf(firsts[i + 1] - firsts[i], JournalCodec.SEGMENT_ENTRIES.toLong())
            i++
        }
        return out
    }

    // The newest segment and its entries: from memory, else read; a corrupt one is archived and replaced by an
    // empty segment past every seq it could have held.
    private fun newestSegment(): Pair<Long, List<JournalEntry>> {
        newest?.let { return it }
        val first = segmentFirsts().maxOrNull() ?: return (0L to mutableListOf<JournalEntry>()).also { newest = it }
        val entries = try {
            read(first)
        } catch (e: JournalNewerFormatException) {
            null
        }
        val loaded = if (entries != null) first to entries.toMutableList()
        else first + JournalCodec.SEGMENT_ENTRIES to mutableListOf()
        newest = loaded
        return loaded
    }

    // A segment's entries, or null once it was archived as corrupt. A key not held is thrown, never archived.
    private fun read(first: Long): List<JournalEntry>? {
        val f = fileOf(first)
        return try {
            JournalCodec.decodeSegment(first, cipher.open(aadOf(first), f.readBytes()))
        } catch (e: AEADBadTagException) {
            files.archiveCorrupt(f).let { null }
        } catch (e: BadPaddingException) {
            files.archiveCorrupt(f).let { null }
        } catch (e: IllegalArgumentException) {
            files.archiveCorrupt(f).let { null }
        }
    }

    private fun nextSeq(firsts: List<Long>): Long {
        val (first, entries) = newestSegment()
        return maxOf(first + entries.size, (firsts.maxOrNull() ?: 0L))
    }

    private fun segmentFirsts(): List<Long> =
        (dir.listFiles { f -> f.isFile && NAME.matches(f.name) } ?: emptyArray())
            .map { NAME.matchEntire(it.name)!!.groupValues[1].toLong(16) }

    private fun fileOf(first: Long) = File(dir, "seg-%016x.bin".format(first))

    private fun aadOf(first: Long): ByteArray = ByteBuffer.allocate(AAD_PREFIX.size + 8).put(AAD_PREFIX).putLong(first).array()

    private companion object {
        val NAME = Regex("seg-([0-9a-f]{16})\\.bin")
        val AAD_PREFIX = "airnox.journal.segment.v1".toByteArray(Charsets.US_ASCII)
    }
}
