package app.airnox.vault.journal

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** The segment store on disk: its order, its bounds, and what it does with a locked key and a corrupt segment. */
class SegmentedJournalStoreTest {
    /** AES-GCM under a fixed key with the place as AAD, as the native seal binds it; [locked] withholds the key. */
    class FakeCipher : JournalCipher {
        var locked = false
        var opens = 0
        private val key = SecretKeySpec(ByteArray(32) { it.toByte() }, "AES")
        private val random = SecureRandom()

        override fun seal(aad: ByteArray, plaintext: ByteArray): ByteArray {
            if (locked) throw JournalKeyUnavailableException("locked")
            val iv = ByteArray(12).also { random.nextBytes(it) }
            val c = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
                updateAAD(aad)
            }
            return iv + c.doFinal(plaintext)
        }

        override fun open(aad: ByteArray, sealed: ByteArray): ByteArray {
            if (locked) throw JournalKeyUnavailableException("locked")
            opens++
            require(sealed.size >= 28) { "short" }
            val c = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, sealed.copyOfRange(0, 12)))
                updateAAD(aad)
            }
            return c.doFinal(sealed, 12, sealed.size - 12)
        }
    }

    private val dir = File.createTempFile("journal", "").apply { delete(); mkdirs() }
    private val cipher = FakeCipher()
    private val store = SegmentedJournalStore(dir, cipher)
    private val segment = JournalCodec.SEGMENT_ENTRIES

    @After fun cleanup() { dir.deleteRecursively() }

    private fun record(i: Int, outcome: JournalOutcome = JournalOutcome.SIGNED) = JournalRecord.of(
        1_000L + i, JournalKind.TX_SIGN, outcome, texts = mapOf(JournalField.WALLET_NAME to "w$i"),
    )

    private fun fill(n: Int, capacity: Int = 8192, into: SegmentedJournalStore = store) =
        List(n) { into.append(record(it), capacity) }

    private fun names() = dir.list()!!.sorted()
    private fun seg(first: Long) = File(dir, "seg-%016x.bin".format(first))
    private fun flip(f: File) = f.writeBytes(f.readBytes().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() })
    private fun allSeqs(s: SegmentedJournalStore = store) = s.page(null, 100_000).entries.map { it.seq }

    @Test fun appendsPageBackNewestFirst() {
        val written = fill(5)
        assertEquals(listOf(0L, 1, 2, 3, 4), written.map { it.seq })
        val page = store.page(null, 10)
        assertEquals(written.reversed(), page.entries)
        assertNull(page.before)
        assertEquals(0, page.unreadable)
    }

    @Test fun theEntryPastASegmentOpensTheNextOne() {
        fill(segment)
        assertEquals(listOf("seg-0000000000000000.bin"), names())
        fill(1)
        assertEquals(listOf("seg-0000000000000000.bin", "seg-%016x.bin".format(segment)), names())
        assertEquals((0L..segment.toLong()).toList().reversed(), allSeqs())
    }

    @Test fun anAppendReadsNothingBackItHoldsTheNewestSegment() {
        fill(3)
        assertEquals(0, cipher.opens)
        store.forget()
        store.append(record(9), 8192)
        assertEquals(1, cipher.opens)
    }

    @Test fun aColdStoreContinuesTheSequence() {
        fill(segment + 3)
        val cold = SegmentedJournalStore(dir, cipher)
        assertEquals(segment + 3L, cold.append(record(0), 8192).seq)
        assertEquals((0L..segment + 3L).toList().reversed(), allSeqs(cold))
    }

    @Test fun theOldestSegmentsGoOnceTheRestHoldTheCapacity() {
        val capacity = 2 * segment
        fill(3 * segment, capacity)
        // Three full segments: the second and third hold the capacity, so the first went.
        assertEquals(listOf(segment.toLong(), 2L * segment).map { "seg-%016x.bin".format(it) }, names())
        fill(1, capacity)
        assertEquals(3, names().size) // the fourth segment's single entry does not yet replace a whole segment
        assertTrue(allSeqs().size >= capacity)
    }

    @Test fun aTrimSweepsTheResidueOfWhatItDeletes() {
        fill(segment)
        File(dir, seg(0).name + ".corrupt-20260101T000000Z").writeBytes(byteArrayOf(1))
        File(dir, seg(0).name + ".tmp").writeBytes(byteArrayOf(1))
        fill(2 * segment, capacity = segment)
        assertTrue(names().none { it.startsWith(seg(0).name) })
    }

    @Test fun aLowerCapacityTrimsAtOnce() {
        fill(4 * segment)
        store.trim(segment)
        assertEquals(listOf("seg-%016x.bin".format(3L * segment)), names())
    }

    @Test fun aLockedKeyWritesNothingAndKeepsTheSequence() {
        fill(2)
        cipher.locked = true
        val before = names().map { File(dir, it).readBytes() }
        assertThrows(JournalKeyUnavailableException::class.java) { store.append(record(7), 8192) }
        assertEquals(before.map { it.toList() }, names().map { File(dir, it).readBytes().toList() })
        cipher.locked = false
        assertEquals(2L, store.append(record(7), 8192).seq)
    }

    @Test fun aLockedKeyNeverArchives() {
        fill(segment + 1)
        val cold = SegmentedJournalStore(dir, cipher)
        cipher.locked = true
        assertThrows(JournalKeyUnavailableException::class.java) { cold.page(null, 10) }
        assertThrows(JournalKeyUnavailableException::class.java) { cold.append(record(0), 8192) }
        assertEquals(2, names().size)
        assertTrue(names().none { "corrupt" in it })
    }

    @Test fun aFailedWriteKeepsTheSequence() {
        fill(2)
        dir.setWritable(false)
        try {
            assertThrows(IOException::class.java) { store.append(record(7), 8192) }
        } finally {
            dir.setWritable(true)
        }
        assertEquals(2L, store.append(record(7), 8192).seq)
        assertEquals(listOf(2L, 1, 0), allSeqs(SegmentedJournalStore(dir, cipher)))
    }

    @Test fun aBadTagSegmentIsArchivedAndSkipped() {
        fill(2 * segment + 1)
        flip(seg(segment.toLong()))
        val cold = SegmentedJournalStore(dir, cipher)
        val page = cold.page(null, 100_000)
        assertEquals(1, page.unreadable)
        assertEquals((0L until segment).toList() + 2L * segment, page.entries.map { it.seq }.sorted())
        assertTrue(names().any { it.startsWith(seg(segment.toLong()).name + ".corrupt-") })
        assertTrue(!seg(segment.toLong()).exists())
    }

    @Test fun aMalformedPlaintextIsArchivedLikeABadTag() {
        fill(1)
        seg(0).writeBytes(cipher.seal(aadOf(0), byteArrayOf(1, 2, 3)))
        val page = SegmentedJournalStore(dir, cipher).page(null, 10)
        assertEquals(1, page.unreadable)
        assertTrue(names().single().startsWith(seg(0).name + ".corrupt-"))
    }

    @Test fun aSegmentMovedToAnotherPlaceDoesNotOpen() {
        fill(segment)
        // The first segment, renamed to stand where the second would: its seal names its own place.
        seg(0).renameTo(seg(segment.toLong()))
        val page = SegmentedJournalStore(dir, cipher).page(null, 10)
        assertEquals(1, page.unreadable)
        assertTrue(page.entries.isEmpty())
    }

    @Test fun aSealForAnotherPlaceDoesNotOpenEvenWhenItsContentsNameThisOne() {
        fill(segment + 1)
        // Contents that say "I am the segment at 64", sealed for place 0: only the seal's place can refuse them.
        val contents = JournalCodec.encodeSegment(segment.toLong(), listOf(JournalEntry(segment.toLong(), record(1))))
        seg(segment.toLong()).writeBytes(cipher.seal(aadOf(0), contents))
        val page = SegmentedJournalStore(dir, cipher).page(null, 1000)
        assertEquals(1, page.unreadable)
        assertTrue(page.entries.none { it.seq == segment.toLong() })
    }

    @Test fun aCorruptNewestSegmentIsSetAsideAndAppendsGoOnPastIt() {
        fill(3)
        flip(seg(0))
        val cold = SegmentedJournalStore(dir, cipher)
        val next = cold.append(record(0), 8192)
        assertEquals(segment.toLong(), next.seq)
        assertTrue(names().any { it.startsWith(seg(0).name + ".corrupt-") })
        assertEquals(listOf(next), cold.page(null, 10).entries)
    }

    @Test fun aNewerFormatIsSkippedAndKept() {
        fill(segment + 1)
        val newer = JournalCodec.encodeSegment(0, store.page(null, 1000).entries.filter { it.seq < segment }.reversed())
            .also { it[0] = 2 }
        seg(0).writeBytes(cipher.seal(aadOf(0), newer))
        val cold = SegmentedJournalStore(dir, cipher)
        val page = cold.page(null, 1000)
        assertEquals(1, page.unreadable)
        assertEquals(listOf(segment.toLong()), page.entries.map { it.seq })
        assertTrue(seg(0).exists())
    }

    @Test fun aPageStopsWhenFullAndContinuesFromItsMark() {
        fill(3 * segment)
        cipher.opens = 0
        val cold = SegmentedJournalStore(dir, cipher)
        val first = cold.page(null, 10)
        assertEquals((3L * segment - 10 until 3L * segment).toList().reversed(), first.entries.map { it.seq })
        assertEquals(1, cipher.opens) // only the newest segment was read
        val second = cold.page(first.before, 60)
        assertEquals((3L * segment - 70 until 3L * segment - 10).toList().reversed(), second.entries.map { it.seq })
        assertEquals(3L * segment - 70, second.before)
    }

    @Test fun aFilterReadsOnUntilThePageIsFull() {
        repeat(3 * segment) { store.append(record(it, if (it % 50 == 0) JournalOutcome.SIGNED else JournalOutcome.TIMED_OUT), 8192) }
        val page = store.page(null, 3) { it.record.important }
        assertEquals(listOf(150L, 100L, 50L), page.entries.map { it.seq })
        val rest = store.page(page.before, 3) { it.record.important }
        assertEquals(listOf(0L), rest.entries.map { it.seq })
        assertNull(rest.before)
    }

    @Test fun whatIsOnDiskIsSealed() {
        store.append(JournalRecord.of(1, JournalKind.WALLET_ADD, JournalOutcome.CREATED,
            texts = mapOf(JournalField.WALLET_NAME to "PlainNameMarker")), 8192)
        val bytes = seg(0).readBytes()
        val marker = "PlainNameMarker".toByteArray()
        assertTrue((0..bytes.size - marker.size).none { i -> bytes.copyOfRange(i, i + marker.size).contentEquals(marker) })
        assertArrayEquals(marker, SegmentedJournalStore(dir, cipher).page(null, 1).entries.single()
            .record.texts.getValue(JournalField.WALLET_NAME).toByteArray())
    }

    @Test fun aCapacityBelowOneSegmentIsRefused() {
        assertThrows(IllegalArgumentException::class.java) { store.append(record(0), segment - 1) }
    }

    @Test
    fun `removable counts what a trim would delete, and deletes nothing`() {
        fill(2 * segment - 1)
        assertEquals("the newer segment does not hold the capacity yet", 0L, store.removable(segment))
        fill(1)
        assertEquals("at exactly the capacity the oldest segment goes", segment.toLong(), store.removable(segment))
        fill(segment + 1)
        assertEquals(2L * segment, store.removable(segment))
        assertEquals(segment.toLong(), store.removable(2 * segment))
        assertEquals(0L, store.removable(4 * segment))
        val before = allSeqs()
        assertEquals("a count deletes nothing", 3 * segment + 1, before.size)
        val removable = store.removable(segment)
        store.trim(segment)
        assertEquals(removable, (before.size - allSeqs().size).toLong())
        assertEquals(2L * segment, allSeqs().min())
    }

    @Test fun keepsAllFromIsTheSmallestCapacityATrimDeletesNothingAt() {
        assertEquals(0L, store.keepsAllFrom())
        fill(segment + 5)
        assertEquals(6L, store.keepsAllFrom())
        fill(3 * segment)
        val least = store.keepsAllFrom()
        assertEquals(0L, store.removable(least.toInt()))
        assertEquals(segment.toLong(), store.removable(least.toInt() - 1))
    }

    @Test fun keepsAllFromCountsTheAppendsAboutToBeMade() {
        assertEquals("an empty store: the second segment opens at 64", 7L, store.keepsAllFrom(segment + 6L))
        fill(segment)
        assertEquals("one full segment trims at nothing now", 0L, store.keepsAllFrom())
        assertEquals("64 + 11 held, the second segment from 64", 12L, store.keepsAllFrom(11))
        fill(3 * segment + 5)
        val least = store.keepsAllFrom(1)
        assertEquals(store.keepsAllFrom() + 1, least)
        fill(1)
        assertEquals(0L, store.removable(least.toInt()))
        assertEquals(segment.toLong(), store.removable(least.toInt() - 1))
    }

    @Test fun aSegmentSetAsideLeavesAGapThatIsNotCountedAsEntries() {
        fill(segment + 3)
        flip(seg(segment.toLong()))
        val cold = SegmentedJournalStore(dir, cipher)
        fill(segment, into = cold)
        assertTrue("appends went on past the set-aside segment", seg(2L * segment).exists())
        assertEquals("only the oldest segment's own entries", segment.toLong(), cold.removable(segment))
        val before = allSeqs(cold).size
        cold.trim(segment)
        assertEquals(segment, before - allSeqs(cold).size)
    }

    private fun aadOf(first: Long): ByteArray =
        java.nio.ByteBuffer.allocate(25 + 8).put("airnox.journal.segment.v1".toByteArray()).putLong(first).array()
}
