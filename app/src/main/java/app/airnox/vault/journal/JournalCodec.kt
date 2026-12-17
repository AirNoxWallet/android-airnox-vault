package app.airnox.vault.journal

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.BufferUnderflowException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/** The journal's binary form, big-endian, strict both ways. Reading REFUSES anything else with
 * [IllegalArgumentException], never a partial entry: an unknown version, kind, outcome or field, a text over its
 * bound or not UTF-8, a count past [SEGMENT_ENTRIES], a length past the bytes, a trailing byte. */
object JournalCodec {
    const val RECORD_VERSION = 1
    const val SEGMENT_VERSION = 1

    /** Entries per segment: the append reseals one segment, so this bounds the work of one append. */
    const val SEGMENT_ENTRIES = 64

    /** The largest encoded entry. Every record [JournalRecord.of] builds fits it: every bound read as UTF-8 bytes
     * fits well inside it, and a record that would pass it has its texts cut to those bounds. */
    const val MAX_ENTRY_BYTES = 32 * 1024

    // Record version, seq, at ms, kind and outcome.
    private const val ENTRY_HEADER_BYTES = 1 + 8 + 8 + 1 + 1

    /** [entry]'s bytes. One past [MAX_ENTRY_BYTES] is a writer's mistake: refused, never written cut short. */
    fun encodeEntry(entry: JournalEntry): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).run {
            val r = entry.record
            writeByte(RECORD_VERSION)
            writeLong(entry.seq)
            writeLong(r.atMs)
            writeByte(r.kind.code)
            writeByte(r.outcome.code)
            writeFields(r.texts, r.numbers)
            writeByte(r.items.size)
            r.items.forEach { writeFields(it.texts, it.numbers) }
        }
        return bytes.toByteArray().also { require(it.size <= MAX_ENTRY_BYTES) { "journal: entry too large" } }
    }

    /** The size [encodeEntry] gives [record] under any seq: the seq is fixed width. */
    fun encodedSize(record: JournalRecord): Int =
        ENTRY_HEADER_BYTES + fieldsSize(record.texts, record.numbers) + 1 +
            record.items.sumOf { fieldsSize(it.texts, it.numbers) }

    fun decodeEntry(bytes: ByteArray): JournalEntry {
        val b = ByteBuffer.wrap(bytes)
        val entry = guarded { readEntry(b) }
        require(!b.hasRemaining()) { "journal: trailing bytes after an entry" }
        return entry
    }

    /** The plaintext of a segment holding [entries], which must be consecutive from [firstSeq]. */
    fun encodeSegment(firstSeq: Long, entries: List<JournalEntry>): ByteArray {
        require(entries.size <= SEGMENT_ENTRIES) { "journal: ${entries.size} entries in one segment" }
        entries.forEachIndexed { i, e -> require(e.seq == firstSeq + i) { "journal: seq ${e.seq} out of order" } }
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).run {
            writeByte(SEGMENT_VERSION)
            writeLong(firstSeq)
            writeShort(entries.size)
            entries.forEach { e ->
                val encoded = encodeEntry(e)
                writeShort(encoded.size)
                write(encoded)
            }
        }
        return bytes.toByteArray()
    }

    /** The entries of a segment's plaintext, checked against the [firstSeq] its name and seal carry. */
    fun decodeSegment(firstSeq: Long, bytes: ByteArray): List<JournalEntry> {
        val b = ByteBuffer.wrap(bytes)
        return guarded {
            val version = b.get().toInt() and 0xff
            if (version > SEGMENT_VERSION) throw JournalNewerFormatException(version)
            require(version == SEGMENT_VERSION) { "journal: segment version $version" }
            require(b.long == firstSeq) { "journal: a segment under another seq" }
            val count = b.short.toInt() and 0xffff
            require(count in 1..SEGMENT_ENTRIES) { "journal: $count entries in a segment" }
            val entries = List(count) { i ->
                val length = b.short.toInt() and 0xffff
                require(length <= b.remaining()) { "journal: an entry past the segment" }
                val body = ByteArray(length).also { b.get(it) }
                decodeEntry(body).also { require(it.seq == firstSeq + i) { "journal: seq out of order" } }
            }
            require(!b.hasRemaining()) { "journal: trailing bytes after a segment" }
            entries
        }
    }

    // The field count, then per text its code, length and UTF-8 as written below, per number its code and value.
    private fun fieldsSize(texts: Map<JournalField, String>, numbers: Map<JournalField, Long>): Int =
        1 + texts.values.sumOf { 1 + 2 + it.toByteArray(Charsets.UTF_8).size } + numbers.size * (1 + 8)

    private fun DataOutputStream.writeFields(texts: Map<JournalField, String>, numbers: Map<JournalField, Long>) {
        val fields = (texts.keys + numbers.keys).sortedBy { it.code }
        writeByte(fields.size)
        fields.forEach { f ->
            writeByte(f.code)
            if (f.text) {
                val utf8 = texts.getValue(f).toByteArray(Charsets.UTF_8)
                writeShort(utf8.size)
                write(utf8)
            } else {
                writeLong(numbers.getValue(f))
            }
        }
    }

    private fun readEntry(b: ByteBuffer): JournalEntry {
        val version = b.get().toInt() and 0xff
        require(version == RECORD_VERSION) { "journal: record version $version" }
        val seq = b.long
        require(seq >= 0) { "journal: a negative seq" }
        val at = b.long
        val kind = JournalKind.of(b.get().toInt() and 0xff) ?: throw IllegalArgumentException("journal: unknown kind")
        val outcome = JournalOutcome.of(b.get().toInt() and 0xff)
            ?: throw IllegalArgumentException("journal: unknown outcome")
        val (texts, numbers) = readFields(b)
        val itemCount = b.get().toInt() and 0xff
        require(itemCount <= JournalRecord.MAX_ITEMS) { "journal: $itemCount items" }
        val items = List(itemCount) { readFields(b).let { (t, n) -> JournalItem(t, n) } }
        return JournalEntry(seq, JournalRecord(at, kind, outcome, texts, numbers, items))
    }

    private fun readFields(b: ByteBuffer): Pair<Map<JournalField, String>, Map<JournalField, Long>> {
        val count = b.get().toInt() and 0xff
        val texts = LinkedHashMap<JournalField, String>()
        val numbers = LinkedHashMap<JournalField, Long>()
        var last = 0
        repeat(count) {
            val code = b.get().toInt() and 0xff
            require(code > last) { "journal: fields out of order" }
            last = code
            val field = JournalField.of(code) ?: throw IllegalArgumentException("journal: unknown field $code")
            if (field.text) {
                val length = b.short.toInt() and 0xffff
                require(length <= field.bound * 3 && length <= b.remaining()) { "journal: a text past its bound" }
                texts[field] = utf8(ByteArray(length).also { b.get(it) })
            } else {
                numbers[field] = b.long
            }
        }
        return texts to numbers
    }

    private fun utf8(bytes: ByteArray): String = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString()
    } catch (e: CharacterCodingException) {
        throw IllegalArgumentException("journal: a text that is not UTF-8")
    }

    // A short buffer is a malformed record like any other: one exception type for the caller to classify.
    private inline fun <T> guarded(block: () -> T): T = try {
        block()
    } catch (e: BufferUnderflowException) {
        throw IllegalArgumentException("journal: a record cut short")
    }
}

/** A segment written by a newer build: skipped, never archived as corrupt. */
class JournalNewerFormatException(val version: Int) : Exception("journal: segment version $version is newer")
