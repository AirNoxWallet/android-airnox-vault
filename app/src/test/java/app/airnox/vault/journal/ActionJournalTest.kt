package app.airnox.vault.journal

import app.airnox.vault.crypto.SeedKeystore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The writer: what blocks and what does not, what waits while the key is not held, and what is counted as lost. */
class ActionJournalTest {
    private val dir = File.createTempFile("journal-writer", "").apply { delete(); mkdirs() }
    private val key = FakeJournalKey()
    private val envelope = FakeJournalEnvelope()
    private val keyFile = JournalKeyFile(dir, envelope, key) { SeedKeystore.KdfCost(2, 64L shl 20) }
    private var stored: () -> Int? = { null }
    private val journal = ActionJournal(dir, key, keyFile, envelope, capacity = { stored() }, clock = { 42L })
    private val pw = "a test password".toCharArray()
    private val pending get() = File(dir, ActionJournal.PENDING_FILE)

    @After fun cleanup() {
        key.close()
        dir.deleteRecursively()
    }

    private fun rename(i: Int) = JournalRecord.of(
        i.toLong(), JournalKind.WALLET_RENAME, JournalOutcome.RENAMED, texts = mapOf(JournalField.NEW_NAME to "n$i"),
    )

    private fun lockout(failures: Long) = JournalRecord.of(
        failures, JournalKind.UNLOCK_LOCKOUT, JournalOutcome.LOCKED_OUT, numbers = mapOf(JournalField.FAILURES to failures),
    )

    private fun approval() = JournalRecord.of(7L, JournalKind.TX_SIGN, JournalOutcome.APPROVED)

    /** Every entry, oldest first. */
    private fun all(): List<JournalEntry> = journal.page(null, 10_000).entries.reversed()

    private fun kinds() = all().map { it.record.kind }

    @Test
    fun `record queues and returns, and the entry is written once the key opens`() {
        journal.record(rename(1))
        assertEquals(JournalKeyOutcome.CREATED, journal.openKey(pw))
        journal.record(rename(2))
        assertEquals(listOf("n1", "n2"), all().map { it.record.texts[JournalField.NEW_NAME] })
        assertEquals(listOf(0L, 1L), all().map { it.seq })
    }

    @Test
    fun `recordDurably returns only once the entry is on disk`() {
        journal.openKey(pw)
        key.sealDelayMs = 300
        val started = System.nanoTime()
        val result = journal.recordDurably(approval())
        assertTrue("it waited for the seal and the write", System.nanoTime() - started >= 300_000_000L)
        assertTrue(result is DurableResult.Written)
        key.sealDelayMs = 0
        // A cold store over the same directory reads it: it is on disk, not only in the writer's cache.
        val cold = SegmentedJournalStore(dir, key).page(null, 10).entries
        assertEquals(listOf(JournalOutcome.APPROVED), cold.map { it.record.outcome })
    }

    @Test
    fun `recordDurably refuses within its deadline without the key, and the refused entry is never written`() {
        val started = System.nanoTime()
        val result = journal.recordDurably(approval(), deadlineMs = 200)
        val tookMs = (System.nanoTime() - started) / 1_000_000
        assertEquals(DurableResult.Refused(DurableResult.Cause.KEY_NOT_HELD), result)
        assertTrue("took $tookMs ms", tookMs in 200..1_500)
        journal.openKey(pw)
        assertTrue(kinds().none { it == JournalKind.TX_SIGN })
    }

    @Test
    fun `a durable entry waiting when the key opens is written`() {
        val waiter = Thread { assertTrue(journal.recordDurably(approval(), deadlineMs = 5_000) is DurableResult.Written) }
        waiter.start()
        Thread.sleep(100)
        journal.openKey(pw)
        waiter.join()
        assertEquals(listOf(JournalKind.TX_SIGN), kinds())
    }

    @Test
    fun `a failed write refuses a durable entry and counts a best-effort one as lost`() {
        journal.openKey(pw)
        key.failSeal = true
        assertEquals(DurableResult.Refused(DurableResult.Cause.STORAGE), journal.recordDurably(approval()))
        journal.record(rename(1))
        journal.page(null, 1) // a barrier: the writer has tried it
        key.failSeal = false
        journal.record(rename(2))
        val written = all()
        assertEquals(listOf(JournalKind.JOURNAL_GAP, JournalKind.WALLET_RENAME), written.map { it.record.kind })
        assertEquals(1L, written[0].record.numbers[JournalField.COUNT])
        assertEquals(JournalGapReason.NOT_RECORDED.code, written[0].record.numbers[JournalField.GAP_REASON])
    }

    @Test
    fun `without the key only the pending kinds go to pending_bin, and the merge moves them once, in order`() {
        journal.openKey(pw)
        journal.close()
        journal.record(lockout(5))
        journal.record(rename(1))
        journal.record(lockout(6))
        journal.page(null, 1) // a barrier: the writer has run the three
        assertTrue(pending.isFile)
        val parked = JournalCodec.decodeSegment(0, envelope.unwrap(pending.readBytes())).map { it.record.kind }
        assertEquals(listOf(JournalKind.UNLOCK_LOCKOUT, JournalKind.UNLOCK_LOCKOUT), parked)
        journal.openKey(pw)
        assertFalse(pending.exists())
        assertEquals(
            listOf(JournalKind.UNLOCK_LOCKOUT, JournalKind.UNLOCK_LOCKOUT, JournalKind.WALLET_RENAME),
            kinds(),
        )
        assertEquals(listOf(5L, 6L), all().take(2).map { it.record.numbers[JournalField.FAILURES] })
        journal.close()
        journal.openKey(pw)
        assertEquals("a second open merges nothing again", 3, all().size)
    }

    @Test
    fun `pending kinds wait in memory while the Keystore is locked too`() {
        envelope.locked = true
        journal.record(lockout(5))
        journal.page(null, 1)
        assertFalse(pending.exists())
        envelope.locked = false
        journal.openKey(pw)
        assertEquals(listOf(JournalKind.UNLOCK_LOCKOUT), kinds())
    }

    @Test
    fun `the queue past its bound writes one gap entry with the count`() {
        repeat(ActionJournal.QUEUE_BOUND + 3) { journal.record(rename(it)) }
        journal.openKey(pw)
        val written = all()
        assertEquals(ActionJournal.QUEUE_BOUND + 1, written.size)
        assertEquals(JournalKind.JOURNAL_GAP, written[0].record.kind)
        assertEquals(3L, written[0].record.numbers[JournalField.COUNT])
        assertEquals("the oldest are kept", "n0", written[1].record.texts[JournalField.NEW_NAME])
    }

    @Test
    fun `a key nobody can open starts the journal with a key-lost gap`() {
        journal.openKey(pw)
        journal.record(rename(1))
        journal.close()
        assertEquals(JournalKeyOutcome.RESTARTED, journal.openKey("not the one".toCharArray()))
        val written = all()
        assertEquals(listOf(JournalKind.JOURNAL_GAP), written.map { it.record.kind })
        assertEquals(JournalGapReason.KEY_LOST.code, written[0].record.numbers[JournalField.GAP_REASON])
        assertEquals(0L, written[0].seq)
    }

    @Test
    fun `a new app password while the key is held keeps the journal readable under it`() {
        assertFalse("nothing to re-seal without the key", journal.passwordChanged("new one".toCharArray()))
        journal.openKey(pw)
        journal.record(rename(1))
        assertTrue(journal.passwordChanged("new one".toCharArray()))
        journal.close()
        assertEquals(JournalKeyOutcome.OPENED, journal.openKey("new one".toCharArray()))
        assertEquals(listOf("n1"), all().map { it.record.texts[JournalField.NEW_NAME] })
    }

    @Test
    fun `close zeroes the key and later entries wait for the next open`() {
        journal.openKey(pw)
        journal.record(rename(1))
        journal.close()
        assertFalse(key.held)
        assertFalse(journal.keyHeld)
        journal.record(rename(2))
        journal.openKey(pw)
        assertEquals(listOf("n1", "n2"), all().map { it.record.texts[JournalField.NEW_NAME] })
    }

    private fun fill(n: Int) {
        repeat(n) { journal.record(rename(it)) }
        journal.page(null, 1) // behind the records on the writer
    }

    @Test
    fun `the stored size is read at open, and nothing stored keeps 1024`() {
        journal.openKey(pw)
        fill(1024 + 64 + 1)
        assertTrue("the oldest segment went", all().size < 1024 + 64 + 1)
        assertEquals(64L, all().first().seq)
        journal.close()
        stored = { 2048 }
        journal.openKey(pw)
        fill(1024)
        assertEquals("the size read at open keeps them all", 1024 + 64 + 1 - 64 + 1024, all().size)
    }

    @Test
    fun `a size that cannot be read leaves the one in force`() {
        stored = { 2048 }
        journal.openKey(pw)
        journal.close()
        stored = { throw IllegalStateException("store") }
        journal.openKey(pw)
        fill(1100)
        assertEquals(1100, all().size)
    }

    // A journal of [n] entries kept at 8192, then a fresh process's journal over it, opened with [read] as the size.
    private fun reopenedWith(n: Int, read: () -> Int?): ActionJournal {
        stored = { 8192 }
        journal.openKey(pw)
        fill(n)
        journal.close()
        return ActionJournal(dir, key, keyFile, envelope, capacity = read, clock = { 42L }).also { it.openKey(pw) }
    }

    private fun ActionJournal.size(): Int = page(null, 100_000).entries.size

    @Test
    fun `a first open whose size cannot be read deletes nothing`() {
        val next = reopenedWith(5000) { throw IllegalStateException("store") }
        next.record(rename(0))
        assertEquals(5001, next.size())
    }

    @Test
    fun `a size that is missing, as after a reset of the settings, deletes nothing`() {
        val next = reopenedWith(5000) { null }
        next.record(rename(0))
        assertEquals(5001, next.size())
    }

    @Test
    fun `a stored size smaller than what is held deletes nothing at open, and the ring then runs at a choice holding it`() {
        val next = reopenedWith(1500) { 1024 }
        next.record(rename(0))
        assertEquals(1501, next.size())
        repeat(600) { next.record(rename(it)) }
        assertTrue("past 2048 the oldest go", next.size() in 2048..2048 + 64)
    }

    // [n] entries kept at 8192, closed, then a fresh process's journal over them with no stored size, given [before]
    // while its key is not held yet, then opened.
    private fun reopenedAfter(n: Int, before: ActionJournal.() -> Unit): ActionJournal {
        stored = { 8192 }
        journal.openKey(pw)
        fill(n)
        journal.close()
        return ActionJournal(dir, key, keyFile, envelope, capacity = { null }, clock = { 42L }).also {
            it.before()
            it.openKey(pw)
        }
    }

    @Test
    fun `an entry queued before the open is written without deleting any, though what is held sits on a size`() {
        // segments of 64 from 0: next - 64 = 2047, so 2048 holds everything now and one append more would trim it
        val next = reopenedAfter(2111) { record(rename(0)) }
        assertEquals(2112, next.size())
        assertEquals(0L, next.page(null, 100_000).entries.last().seq)
    }

    @Test
    fun `an entry waiting in pending_bin is merged at open without deleting any`() {
        stored = { 8192 }
        journal.openKey(pw)
        fill(2111)
        journal.close()
        journal.record(lockout(3)) // the key is not held: it goes to pending.bin
        journal.close() // behind the record on the writer
        assertTrue(pending.isFile)
        val next = ActionJournal(dir, key, keyFile, envelope, capacity = { null }, clock = { 42L })
        next.openKey(pw)
        assertEquals(2112, next.size())
        assertEquals(0L, next.page(null, 100_000).entries.last().seq)
    }

    @Test
    fun `the gap entry an open writes for what was lost is counted with the queue`() {
        // 1855 held: 1792 holds them, 256 queued and their gap entry make 2049, one past 2048
        val next = reopenedAfter(1855) { repeat(ActionJournal.QUEUE_BOUND + 1) { record(rename(it)) } }
        assertEquals(1855 + ActionJournal.QUEUE_BOUND + 1, next.size())
        assertEquals(0L, next.page(null, 100_000).entries.last().seq)
    }

    @Test
    fun `resize counts and deletes in one step, the oldest entries now`() {
        stored = { 2048 }
        journal.openKey(pw)
        fill(1100)
        assertEquals(JournalResize.Ask(64L), journal.resize(1024, 0L))
        assertEquals("a refused size deletes nothing", 1100, all().size)
        assertEquals(JournalResize.Done, journal.resize(1024, 64L))
        assertEquals(1100 - 64, all().size)
        assertEquals(64L, all().first().seq)
        fill(64)
        assertEquals("appends keep the new size: the next segment went", 1100 - 64, all().size)
        assertEquals(128L, all().first().seq)
    }

    @Test
    fun `entries that arrive between the count and the yes are asked about again, and nothing goes`() {
        stored = { 2048 }
        journal.openKey(pw)
        fill(1100)
        assertEquals(JournalResize.Ask(64L), journal.resize(1024, 0L))
        fill(52) // the newest segment fills: one more segment would go
        assertEquals(JournalResize.Ask(128L), journal.resize(1024, 64L))
        assertEquals(1152, all().size)
        assertEquals(JournalResize.Done, journal.resize(1024, 128L))
        assertEquals(1152 - 128, all().size)
    }

    @Test
    fun `a size is judged by the one in force, not by what was stored`() {
        val next = reopenedWith(5000) { 1024 }
        val asked = next.resize(2048, 0L)
        assertTrue("$asked", asked is JournalResize.Ask && asked.removed!! > 0)
        assertEquals(5000, next.size())
    }

    @Test
    fun `resize to a larger size deletes nothing, and the next append keeps it`() {
        journal.openKey(pw)
        fill(1080)
        assertEquals(JournalResize.Done, journal.resize(2048, 0L))
        fill(20)
        assertEquals(1100, all().size)
    }

    @Test
    fun `without the key a smaller size cannot be counted, and only an offered size is taken`() {
        assertEquals(JournalResize.Done, journal.resize(2048, 0L))
        assertEquals(JournalResize.Ask(null), journal.resize(1024, 0L))
        assertEquals("a yes to an uncounted size takes it", JournalResize.Done, journal.resize(1024, null))
        assertThrowsArgument { journal.resize(1000, null) }
        assertThrowsArgument { journal.resize(64, null) }
    }

    @Test
    fun `the largest approval is written, not refused`() {
        journal.openKey(pw)
        val largest = JournalWorstCase.record(JournalKind.TX_SIGN, JournalOutcome.APPROVED)
        val result = journal.recordDurably(largest)
        assertTrue("$result", result is DurableResult.Written)
        assertEquals(listOf(largest), all().map { it.record })
    }

    @Test
    fun `the largest entry recorded in passing is read back itself, with no gap`() {
        journal.openKey(pw)
        val largest = JournalWorstCase.record(JournalKind.TX_SIGN, JournalOutcome.SIGNED)
        journal.record(largest)
        journal.record(rename(1))
        assertEquals(listOf(largest, rename(1)), all().map { it.record })
    }

    private fun assertThrowsArgument(block: () -> Unit) {
        val thrown = runCatching(block).exceptionOrNull()
        assertTrue("$thrown", thrown is IllegalArgumentException)
    }
}
