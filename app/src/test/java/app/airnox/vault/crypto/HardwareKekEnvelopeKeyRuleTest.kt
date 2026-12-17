package app.airnox.vault.crypto

import app.airnox.vault.transport.SapPeerStoreEnvelope
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/** When a hardware envelope may make a new key: never on one missed keystore read, and never while a document
 * sealed under its alias is on disk, as each envelope's storage finds it. */
class HardwareKekEnvelopeKeyRuleTest {

    private val root: File = Files.createTempDirectory("hke").toFile()
    private val key: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val made = mutableListOf<SecretKey>()
    private val pauses = mutableListOf<Long>()
    private var reads = 0

    @After
    fun cleanup() {
        root.setReadable(true)
        root.deleteRecursively()
    }

    private fun answers(vararg keys: SecretKey?): () -> SecretKey? {
        val queue = ArrayDeque(keys.toList())
        return { reads++; queue.removeFirst() }
    }

    private fun missing(): () -> SecretKey? = { reads++; null }

    private fun newKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey().also { made.add(it) }

    private fun put(dir: File, name: String) {
        dir.mkdirs()
        File(dir, name).writeBytes(byteArrayOf(1, 2, 3))
    }

    // The wrap's verdict with every read missing: true when it refused, false when it made one key.
    private fun refusesWithEveryReadMissing(envelope: HardwareKekEnvelope): Boolean {
        made.clear()
        reads = 0
        val refused = try {
            envelope.keyForWrap(missing(), { pauses.add(it) }) { newKey() }
            false
        } catch (e: HardwareEnvelopeLockedException) {
            true
        }
        assertEquals("every read is tried first", 3, reads)
        assertEquals(if (refused) 0 else 1, made.size)
        return refused
    }

    @Test
    fun `two missed reads then the key give the key back after two pauses, and no key is made`() {
        val vault = File(root, "vault").apply { mkdirs() }
        val found = WalletRecordEnvelope(vault).keyForWrap(answers(null, null, key), { pauses.add(it) }) { newKey() }
        assertSame(key, found)
        assertEquals(listOf(500L, 500L), pauses)
        assertTrue(made.isEmpty())
    }

    @Test
    fun `every read missing while a record is sealed refuses as locked, and no key is made`() {
        val vault = File(root, "vault")
        put(vault, "aaaa1111aaaa1111.meta")
        assertTrue(refusesWithEveryReadMissing(WalletRecordEnvelope(vault)))
        assertEquals(listOf(500L, 500L), pauses)
    }

    @Test
    fun `every read missing with nothing sealed makes one key`() {
        assertFalse(refusesWithEveryReadMissing(WalletRecordEnvelope(File(root, "vault"))))
    }

    @Test
    fun `an unwrap re-reads a missed key, and refuses as locked only when every read missed`() {
        val envelope = AddressMetaEnvelope(root)
        assertSame(key, envelope.keyForUnwrap(answers(null, null, key)) { pauses.add(it) })
        assertEquals(listOf(500L, 500L), pauses)
        reads = 0
        assertThrows(HardwareEnvelopeLockedException::class.java) { envelope.keyForUnwrap(missing()) {} }
        assertEquals(3, reads)
    }

    @Test
    fun `the ledger key, replaced on every write, is made at once on a miss whatever is on disk, and its unwrap re-reads`() {
        put(File(root, "lock"), "unlock_attempts.bin")
        val found = UnlockAttemptsEnvelope.keyForWrap(missing(), { pauses.add(it) }) { newKey() }
        assertSame(made.single(), found)
        assertEquals(1, reads)
        assertTrue(pauses.isEmpty())
        assertSame(key, UnlockAttemptsEnvelope.keyForUnwrap(answers(null, null, key)) { pauses.add(it) })
    }

    @Test
    fun `wallet records - only a record file counts, not a seed frame or a set-aside copy`() {
        val vault = File(root, "vault")
        put(vault, "aaaa1111aaaa1111.swks")
        put(vault, "aaaa1111aaaa1111.meta.corrupt-20261204T000000Z")
        assertFalse(refusesWithEveryReadMissing(WalletRecordEnvelope(vault)))
        put(vault, "aaaa1111aaaa1111.meta")
        assertTrue(refusesWithEveryReadMissing(WalletRecordEnvelope(vault)))
    }

    @Test
    fun `journal - the key file or the pending file counts, a segment does not`() {
        val journal = File(root, "journal")
        put(journal, "seg-0000000000000001.bin")
        assertFalse(refusesWithEveryReadMissing(JournalEnvelope(journal)))
        put(journal, "pending.bin")
        assertTrue(refusesWithEveryReadMissing(JournalEnvelope(journal)))
        File(journal, "pending.bin").delete()
        put(journal, "key.bin")
        assertTrue(refusesWithEveryReadMissing(JournalEnvelope(journal)))
    }

    @Test
    fun `contact books - a book under contacts counts, an address document or a set-aside book does not`() {
        put(File(root, "meta"), "aaaa1111aaaa1111.bin")
        put(File(root, "contacts"), "aaaa1111aaaa1111.bin.corrupt-20261204T000000Z")
        assertFalse(refusesWithEveryReadMissing(ContactBookEnvelope(root)))
        put(File(root, "contacts"), "aaaa1111aaaa1111.bin")
        assertTrue(refusesWithEveryReadMissing(ContactBookEnvelope(root)))
    }

    @Test
    fun `address metadata - a document under meta counts, a contact book does not`() {
        put(File(root, "contacts"), "aaaa1111aaaa1111.bin")
        assertFalse(refusesWithEveryReadMissing(AddressMetaEnvelope(root)))
        put(File(root, "meta"), "aaaa1111aaaa1111.bin")
        assertTrue(refusesWithEveryReadMissing(AddressMetaEnvelope(root)))
    }

    @Test
    fun `SAP static identity - its own file counts, the peer store does not`() {
        val sap = File(root, "sap")
        put(sap, "peers.bin")
        assertFalse(refusesWithEveryReadMissing(SapStaticEnvelope(sap)))
        put(sap, "sap_static.bin")
        assertTrue(refusesWithEveryReadMissing(SapStaticEnvelope(sap)))
    }

    @Test
    fun `peer store - its own file counts, the SAP static identity does not`() {
        val sap = File(root, "sap")
        put(sap, "sap_static.bin")
        assertFalse(refusesWithEveryReadMissing(SapPeerStoreEnvelope(sap)))
        put(sap, "peers.bin")
        assertTrue(refusesWithEveryReadMissing(SapPeerStoreEnvelope(sap)))
    }

    @Test
    fun `a directory that cannot be listed reads as holding a document, one that does not exist as holding none`() {
        assertFalse(holdsDocument(File(root, "absent")) { true })
        val sap = File(root, "sap").apply { mkdirs() }
        assertTrue("the directory is unreadable to this user", sap.setReadable(false) && sap.list() == null)
        try {
            assertTrue(holdsDocument(sap) { false })
            assertTrue(refusesWithEveryReadMissing(SapPeerStoreEnvelope(sap)))
        } finally {
            sap.setReadable(true)
        }
    }

    @Test
    fun `a directory whose status cannot be read reads as holding a document`() {
        val parent = File(root, "denied").apply { mkdirs() }
        val vault = File(parent, "vault").apply { mkdirs() }
        assertTrue(
            "the lookup is denied to this user",
            parent.setExecutable(false) && !vault.exists() && vault.list() == null,
        )
        try {
            assertTrue(holdsDocument(vault) { false })
            assertTrue(refusesWithEveryReadMissing(WalletRecordEnvelope(vault)))
        } finally {
            parent.setExecutable(true)
        }
    }
}
