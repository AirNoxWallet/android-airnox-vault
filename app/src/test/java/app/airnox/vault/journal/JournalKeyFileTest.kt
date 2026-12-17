package app.airnox.vault.journal

import app.airnox.vault.crypto.SeedKeystore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** `key.bin`: created once, opened after; what a key nobody can open sets aside, and what a locked KEK does not. */
class JournalKeyFileTest {
    private val dir = File.createTempFile("journal-key", "").apply { delete(); mkdirs() }
    private val key = FakeJournalKey()
    private val envelope = FakeJournalEnvelope()
    private val keyFile = JournalKeyFile(dir, envelope, key) { SeedKeystore.KdfCost(2, 64L shl 20) }
    private val pw = "a test password".toCharArray()
    private val keyBin get() = File(dir, JournalKeyFile.FILE_NAME)

    @After fun cleanup() { dir.deleteRecursively() }

    private fun segments() = dir.list()!!.filter { Regex("seg-[0-9a-f]{16}\\.bin").matches(it) }.sorted()

    private fun setAside() = dir.list()!!.filter { it.contains(".corrupt-") }.sorted()

    private fun writeSegments(n: Int) {
        val store = SegmentedJournalStore(dir, key)
        repeat(n) {
            store.append(JournalRecord.of(it.toLong(), JournalKind.WALLET_RENAME, JournalOutcome.RENAMED), 1024)
        }
    }

    @Test
    fun `the first open creates the key and a later one opens it`() {
        assertEquals(JournalKeyOutcome.CREATED, keyFile.open(pw))
        assertTrue(keyBin.isFile)
        assertTrue(key.held)
        writeSegments(70)
        key.close()
        assertEquals(JournalKeyOutcome.OPENED, keyFile.open(pw))
        assertEquals(1, key.creates)
        assertEquals(70, SegmentedJournalStore(dir, key).page(null, 100).entries.size)
    }

    @Test
    fun `a password the key was not sealed under sets it and every segment aside and starts again`() {
        keyFile.open(pw)
        writeSegments(70)
        key.close()
        assertEquals(JournalKeyOutcome.RESTARTED, keyFile.open("another one".toCharArray()))
        assertTrue(key.held)
        assertEquals(emptyList<String>(), segments())
        assertEquals("the key and both segments are kept, unread: ${setAside()}", 3, setAside().size)
        assertTrue(setAside().any { it.startsWith("key.bin.corrupt-") })
        key.close()
        assertEquals(JournalKeyOutcome.OPENED, keyFile.open("another one".toCharArray()))
    }

    @Test
    fun `a frame of another kind, a malformed one and a corrupt wrap each start again`() {
        for (forced in listOf(JournalKeyOpen.NOT_A_JOURNAL_KEY, JournalKeyOpen.MALFORMED, JournalKeyOpen.COST_OUT_OF_BOUNDS)) {
            keyFile.open(pw)
            writeSegments(3)
            key.close()
            key.nextOpen = forced
            assertEquals(forced.name, JournalKeyOutcome.RESTARTED, keyFile.open(pw))
            assertTrue(forced.name, segments().isEmpty())
            key.close()
        }
        keyBin.writeBytes(byteArrayOf(0, 1, 2))
        assertEquals(JournalKeyOutcome.RESTARTED, keyFile.open(pw))
    }

    @Test
    fun `a locked KEK or no memory deletes nothing`() {
        keyFile.open(pw)
        writeSegments(70)
        key.close()
        val before = keyBin.readBytes()
        envelope.locked = true
        assertEquals(JournalKeyOutcome.LOCKED, keyFile.open(pw))
        envelope.locked = false
        key.nextOpen = JournalKeyOpen.OUT_OF_MEMORY
        assertEquals(JournalKeyOutcome.FAILED, keyFile.open(pw))
        assertFalse(key.held)
        assertTrue(before.contentEquals(keyBin.readBytes()))
        assertEquals(2, segments().size)
    }

    @Test
    fun `segments without a key are unreadable and go`() {
        keyFile.open(pw)
        writeSegments(3)
        key.close()
        keyBin.delete()
        assertEquals(JournalKeyOutcome.RESTARTED, keyFile.open(pw))
        assertTrue(segments().isEmpty())
    }

    @Test
    fun `a close during the open installs nothing`() {
        keyFile.open(pw)
        key.close()
        key.onGeneration = { key.onGeneration = {}; key.close() }
        assertEquals(JournalKeyOutcome.OVERTAKEN, keyFile.open(pw))
        assertFalse(key.held)
        File(dir, JournalKeyFile.FILE_NAME).delete()
        key.onGeneration = { key.onGeneration = {}; key.close() }
        assertEquals(JournalKeyOutcome.OVERTAKEN, keyFile.open(pw))
        assertFalse(key.held)
    }

    @Test
    fun `a re-seal opens under the new password only`() {
        keyFile.open(pw)
        writeSegments(5)
        keyFile.reseal("new password".toCharArray())
        key.close()
        assertEquals(JournalKeyOutcome.OPENED, keyFile.open("new password".toCharArray()))
        assertEquals(5, SegmentedJournalStore(dir, key).page(null, 10).entries.size)
    }
}
