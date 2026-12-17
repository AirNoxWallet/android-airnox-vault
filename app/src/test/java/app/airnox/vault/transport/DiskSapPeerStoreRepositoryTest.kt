package app.airnox.vault.transport

import app.airnox.vault.crypto.HardwareEnvelope
import app.airnox.vault.crypto.HardwareEnvelopeLockedException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.security.ProviderException
import javax.crypto.AEADBadTagException

/** Pure-JVM coverage (no device, no native) of the repository's SAFETY branching — the security-critical part: an
 * absent document is first-run (not corrupt), a merely-LOCKED envelope is rethrown and NEVER archived (locked !=
 * corrupt), and only a genuine integrity failure is archived. */
class DiskSapPeerStoreRepositoryTest {

    private lateinit var dir: File

    @Before
    fun setup() {
        dir = File.createTempFile("peerstore", "").apply { delete(); mkdirs() }
    }

    @After
    fun cleanup() {
        dir.deleteRecursively()
    }

    /** A fake seal whose unwrap outcome the test dictates; wrap is unused on these paths. */
    private class FakeEnvelope(private val onUnwrap: (ByteArray) -> ByteArray) : HardwareEnvelope {
        override fun wrap(plaintext: ByteArray): ByteArray = byteArrayOf(1) + plaintext
        override fun unwrap(wrapped: ByteArray): ByteArray = onUnwrap(wrapped)
    }

    private fun repo(onUnwrap: (ByteArray) -> ByteArray) =
        DiskSapPeerStoreRepository(dir, FakeEnvelope(onUnwrap))

    private fun writeSealed(bytes: ByteArray = byteArrayOf(1, 2, 3)) =
        File(dir, DiskSapPeerStoreRepository.FILE_NAME).writeBytes(bytes)

    private fun corruptSiblings(): List<File> =
        (dir.listFiles { f -> f.name.startsWith(DiskSapPeerStoreRepository.FILE_NAME + ".corrupt-") } ?: emptyArray()).toList()

    @Test
    fun `an absent document loads as null and is healthy`() {
        val repo = repo { error("unwrap must not be called for an absent file") }
        assertNull(repo.load()) // first run
        assertFalse(repo.quarantineIfCorrupt()) // nothing to archive
        assertTrue(corruptSiblings().isEmpty())
    }

    @Test
    fun `a locked envelope is rethrown and never archived`() {
        writeSealed()
        val repo = repo { throw HardwareEnvelopeLockedException("device locked") }

        // load surfaces the locked signal (retry), not a swallow.
        assertThrows(HardwareEnvelopeLockedException::class.java) { repo.load() }
        // quarantine must PROPAGATE it (locked != corrupt) and leave the file exactly where it is.
        assertThrows(HardwareEnvelopeLockedException::class.java) { repo.quarantineIfCorrupt() }
        assertTrue(File(dir, DiskSapPeerStoreRepository.FILE_NAME).isFile)
        assertTrue(corruptSiblings().isEmpty())
    }

    @Test
    fun `a bad-tag document is archived and the original is moved aside`() {
        writeSealed()
        val repo = repo { throw AEADBadTagException("tampered") }

        assertTrue(repo.quarantineIfCorrupt()) // corrupt -> archived
        assertFalse("the original must be renamed away", File(dir, DiskSapPeerStoreRepository.FILE_NAME).isFile)
        assertEquals(1, corruptSiblings().size)
    }

    @Test
    fun `a malformed envelope is treated as corrupt`() {
        writeSealed()
        // An IllegalArgumentException stands in for the real envelope's bad-version / too-short reject.
        val repo = repo { throw IllegalArgumentException("unrecognized format") }

        assertTrue(repo.quarantineIfCorrupt())
        assertEquals(1, corruptSiblings().size)
    }

    @Test
    fun `load does not swallow a corrupt document`() {
        writeSealed()
        val repo = repo { throw AEADBadTagException("tampered") }
        // load must PROPAGATE corruption; archiving is a separate, explicit step (quarantineIfCorrupt),
        // never a silent side effect of a read.
        assertThrows(AEADBadTagException::class.java) { repo.load() }
        assertTrue("load must not archive", corruptSiblings().isEmpty())
    }

    @Test
    fun `a transient keystore fault is rethrown and never archived`() {
        // An unchecked ProviderException is a keystore or locked-device fault, not corruption: it must be retried.
        // Archiving a healthy file here would drop every grant and replay floor.
        writeSealed()
        val repo = repo { throw ProviderException("keystore busy") }

        assertThrows(ProviderException::class.java) { repo.quarantineIfCorrupt() }
        assertTrue(File(dir, DiskSapPeerStoreRepository.FILE_NAME).isFile)
        assertTrue("a transient fault must never archive", corruptSiblings().isEmpty())
    }

    @Test
    fun `an io error is rethrown and never archived`() {
        // An IOException on a present, healthy file must be retried, not archived.
        writeSealed()
        val repo = repo { throw IOException("transient read fault") }

        assertThrows(IOException::class.java) { repo.quarantineIfCorrupt() }
        assertTrue(File(dir, DiskSapPeerStoreRepository.FILE_NAME).isFile)
        assertTrue(corruptSiblings().isEmpty())
    }
}
