package app.airnox.vault.data

import app.airnox.vault.journal.JournalField
import app.airnox.vault.journal.JournalKind
import app.airnox.vault.journal.JournalOutcome
import app.airnox.vault.journal.RecordingJournalSink
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** The storage epoch: a filesDir whose marker is not [StorageEpoch.CURRENT] loses its vault, its SAP identity and
 * peers, its address books, its contact books and its action journal, and keeps what is not in an old format (the
 * unlock attempt ledger, the settings); the marker is written only after the wipe finished. */
class StorageEpochTest {
    private lateinit var root: File

    @Before
    fun setup() {
        root = File.createTempFile("epoch", "").apply { delete(); mkdirs() }
    }

    @After
    fun cleanup() {
        root.walkTopDown().forEach { it.setWritable(true) }
        root.deleteRecursively()
    }

    private fun put(path: String, text: String = "x") = File(root, path).apply { parentFile!!.mkdirs(); writeText(text) }

    private fun oldStore() {
        put("vault/aaaa1111aaaa1111.swks")
        put("vault/aaaa1111aaaa1111.meta", "BIP-39\nWallet 1")
        put("sap/sap_static.bin")
        put("sap/peers.bin")
        put("meta/aaaa1111aaaa1111.bin")
        put("contacts/aaaa1111aaaa1111.bin")
        put("journal/key.bin")
        put("journal/seg-0000000000000000.bin")
        put("lock/attempts.bin")
        put("datastore/settings.preferences_pb")
    }

    private fun marker() = File(root, StorageEpoch.FILE_NAME)

    private fun left(): List<String> =
        root.walkTopDown().filter { it.isFile && it != marker() }.map { it.relativeTo(root).path }.sorted().toList()

    @Test
    fun `a store from before the epoch is wiped but for the ledger and the settings`() {
        oldStore()
        assertTrue(StorageEpoch.ensure(root))
        assertEquals(listOf("datastore/settings.preferences_pb", "lock/attempts.bin"), left())
        assertEquals("${StorageEpoch.CURRENT}", marker().readText())
    }

    @Test
    fun `a fresh install gets the marker and nothing else`() {
        assertTrue(StorageEpoch.ensure(root))
        assertEquals(emptyList<String>(), left())
        assertEquals("${StorageEpoch.CURRENT}", marker().readText())
    }

    @Test
    fun `a store at the current epoch is left alone`() {
        assertTrue(StorageEpoch.ensure(root))
        oldStore()
        assertTrue(StorageEpoch.ensure(root))
        assertEquals(10, left().size)
    }

    @Test
    fun `any other marker is a wipe`() {
        for (text in listOf("1", "3", "", "garbage")) {
            oldStore()
            marker().writeText(text)
            assertTrue(text, StorageEpoch.ensure(root))
            assertEquals(text, 2, left().size)
        }
    }

    @Test
    fun `a wipe that cannot finish writes no marker`() {
        oldStore()
        File(root, "sap").setWritable(false)
        assertFalse(StorageEpoch.ensure(root))
        assertFalse(marker().exists())

        File(root, "sap").setWritable(true)
        assertTrue(StorageEpoch.ensure(root))
        assertEquals(2, left().size)
    }

    @Test
    fun `a marker with a trailing newline is the current epoch`() {
        oldStore()
        marker().writeText("${StorageEpoch.CURRENT}\n")
        assertTrue(StorageEpoch.ensure(root))
        assertEquals(10, left().size)
    }

    // The journal's side: the reset is the first entry of the journal attached after it.
    private val sink = RecordingJournalSink()
    private val attached = mutableListOf<File>()

    private fun ensureThenJournal(): Boolean =
        StorageEpoch.ensureThenJournal(root, clock = { 55L }) { dir -> attached += dir; sink }

    @Test
    fun `a reset that removed two wallets writes one entry saying so`() {
        oldStore()
        put("vault/bbbb2222bbbb2222.swks")
        put("vault/bbbb2222bbbb2222.meta")
        marker().writeText("1")
        assertTrue(ensureThenJournal())
        assertEquals(listOf(root), attached)
        val r = sink.entries.single().record
        assertEquals(JournalKind.STORAGE_RESET to JournalOutcome.RESET, r.kind to r.outcome)
        assertEquals(55L, r.atMs)
        assertEquals(
            mapOf(
                JournalField.EPOCH_FOUND to 1L,
                JournalField.EPOCH_WRITTEN to StorageEpoch.CURRENT.toLong(),
                JournalField.COUNT to 2L,
            ),
            r.numbers,
        )
        assertTrue("the old journal went with the wallets", left().none { it.startsWith("journal/") })
    }

    @Test
    fun `a store from before the epochs reads as epoch zero`() {
        oldStore()
        assertTrue(ensureThenJournal())
        assertEquals(0L, sink.entries.single().record.numbers[JournalField.EPOCH_FOUND])
        assertEquals(1L, sink.entries.single().record.numbers[JournalField.COUNT])
    }

    @Test
    fun `a fresh install and a current store write no reset`() {
        assertTrue(ensureThenJournal())
        oldStore()
        assertTrue(ensureThenJournal())
        assertEquals(listOf(root, root), attached)
        assertTrue(sink.entries.isEmpty())
    }

    @Test
    fun `a marker that is there but cannot be read refuses and deletes nothing`() {
        oldStore()
        // A directory in the marker's place: reading it throws an IOException for any user, root included.
        marker().mkdirs()
        assertFalse(ensureThenJournal())
        assertEquals(10, left().size)
        assertTrue(marker().isDirectory)
        assertTrue(attached.isEmpty())
        assertTrue(sink.entries.isEmpty())
    }

    @Test
    fun `a marker neither proven there nor proven absent refuses and deletes nothing`() {
        oldStore()
        // A symlink to itself: following it loops, so neither Files.exists nor Files.notExists holds.
        Files.createSymbolicLink(marker().toPath(), marker().toPath())
        assertFalse(ensureThenJournal())
        assertEquals(10, left().size)
        assertTrue(Files.isSymbolicLink(marker().toPath()))
        assertTrue(attached.isEmpty())
        assertTrue(sink.entries.isEmpty())
    }

    @Test
    fun `a wipe that cannot finish attaches no journal`() {
        oldStore()
        File(root, "sap").setWritable(false)
        assertFalse(ensureThenJournal())
        assertTrue(attached.isEmpty())
        assertTrue(sink.entries.isEmpty())
    }
}
