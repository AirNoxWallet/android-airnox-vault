package app.airnox.vault.crypto

import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.security.ProviderException
import javax.crypto.AEADBadTagException

/** Pure-JVM coverage (no device, no native) of the repository's SAFETY branching — the security-critical part: an
 * absent identity is first-run (not corrupt), a merely-LOCKED / hardware-unusable envelope is rethrown and NEVER
 * archived (locked != corrupt), and only a proven integrity failure is archived. */
class DiskSapStaticRepositoryTest {

    private lateinit var dir: File

    @Before
    fun setup() {
        dir = File.createTempFile("sapstatic", "").apply { delete(); mkdirs() }
    }

    @After
    fun cleanup() {
        dir.deleteRecursively()
    }

    private class FakeEnvelope(private val onUnwrap: (ByteArray) -> ByteArray) : HardwareEnvelope {
        override fun wrap(plaintext: ByteArray): ByteArray = byteArrayOf(1) + plaintext
        override fun unwrap(wrapped: ByteArray): ByteArray = onUnwrap(wrapped)
    }

    private fun repo(onUnwrap: (ByteArray) -> ByteArray) =
        DiskSapStaticRepository(dir, FakeEnvelope(onUnwrap), SeedKeystore.KdfCost(2L, 64L shl 20))

    private fun idFile() = File(dir, DiskSapStaticRepository.FILE_NAME)

    private fun writeSealed(bytes: ByteArray = byteArrayOf(1, 2, 3)) = idFile().writeBytes(bytes)

    private fun corruptSiblings(): List<File> =
        (dir.listFiles { f -> f.name.startsWith(DiskSapStaticRepository.FILE_NAME + ".corrupt-") } ?: emptyArray()).toList()

    // ---- withSealedFrame: the guard the whole identity seam rests on ---------------------------------

    @Test
    fun `withSealedFrame refuses when no identity is present, and mints nothing`() {
        // Minting here would open an endpoint on a static this device never persisted — a pairing that looks
        // paired and can never connect, and a session whose handshake can never authenticate. loadOrCreate
        // owns first-run minting; this must refuse.
        val repo = repo { it }
        assertThrows(IllegalStateException::class.java) { repo.withSealedFrame { } }
        assertFalse("nothing was created on disk", idFile().exists())
    }

    @Test
    fun `withSealedFrame zeroizes the frame it lent, on the way out`() {
        // The sealed frame is the device's long-term identity in portable form. It must not outlive the call
        // — a caller that squirrels the reference away should find it emptied rather than usable.
        writeSealed(byteArrayOf(1, 9, 9, 9, 9))
        var lent: ByteArray? = null
        repo { wrapped -> wrapped.copyOfRange(1, wrapped.size) }.withSealedFrame { frame ->
            lent = frame
            assertTrue("the block really saw the frame", frame.any { it != 0.toByte() })
        }
        assertTrue("and it is zeroized once the call returns", lent!!.all { it == 0.toByte() })
    }

    @Test
    fun `withSealedFrame zeroizes even when the block throws`() {
        // The failure path is where a leak would actually happen, so it is the one that must be pinned.
        writeSealed(byteArrayOf(1, 7, 7, 7, 7))
        var lent: ByteArray? = null
        assertThrows(IllegalStateException::class.java) {
            repo { wrapped -> wrapped.copyOfRange(1, wrapped.size) }.withSealedFrame { frame ->
                lent = frame
                throw IllegalStateException("the endpoint failed to open")
            }
        }
        assertTrue("the frame is zeroized on the failure path too", lent!!.all { it == 0.toByte() })
    }

    @Test
    fun `an absent identity is healthy`() {
        val repo = repo { error("unwrap must not be called for an absent file") }
        assertFalse(repo.quarantineIfCorrupt("pw".toCharArray())) // nothing to archive
        assertTrue(corruptSiblings().isEmpty())
    }

    @Test
    fun `a locked envelope is rethrown and never archived`() {
        writeSealed()
        val repo = repo { throw HardwareEnvelopeLockedException("device locked") }

        assertThrows(HardwareEnvelopeLockedException::class.java) { repo.loadOrCreate("pw".toCharArray()) }
        assertThrows(HardwareEnvelopeLockedException::class.java) { repo.quarantineIfCorrupt("pw".toCharArray()) }
        assertTrue(idFile().isFile)
        assertTrue(corruptSiblings().isEmpty())
    }

    @Test
    fun `a bad-tag document is archived and the original is moved aside`() {
        writeSealed()
        val repo = repo { throw AEADBadTagException("tampered") }

        assertTrue(repo.quarantineIfCorrupt("pw".toCharArray()))
        assertFalse("the original must be renamed away", idFile().isFile)
        assertTrue(corruptSiblings().size == 1)
    }

    @Test
    fun `a malformed envelope is treated as corrupt`() {
        writeSealed()
        val repo = repo { throw IllegalArgumentException("unrecognized format") }
        assertTrue(repo.quarantineIfCorrupt("pw".toCharArray()))
        assertTrue(corruptSiblings().size == 1)
    }

    @Test
    fun `a transient keystore fault is rethrown and never archived`() {
        writeSealed()
        val repo = repo { throw ProviderException("keystore busy") }
        assertThrows(ProviderException::class.java) { repo.quarantineIfCorrupt("pw".toCharArray()) }
        assertTrue(idFile().isFile)
        assertTrue(corruptSiblings().isEmpty())
    }

    @Test
    fun `loadOrCreate does not mint over a corrupt present document`() {
        writeSealed()
        val repo = repo { throw AEADBadTagException("tampered") }
        // A corrupt PRESENT identity must propagate, NOT be silently replaced by a freshly-minted one (which
        // would be a silent re-pair). Archiving is the caller's explicit step (quarantineIfCorrupt).
        assertThrows(AEADBadTagException::class.java) { repo.loadOrCreate("pw".toCharArray()) }
        assertTrue("still present, unarchived", idFile().isFile)
        assertTrue(corruptSiblings().isEmpty())
    }

    @Test
    fun `wipe removes the document and its corrupt-archive and tmp residue`() {
        writeSealed()
        // Residue a prior corruption + an interrupted write would leave — each an OLD sealed identity frame.
        File(dir, DiskSapStaticRepository.FILE_NAME + ".corrupt-20260101T000000Z").writeBytes(byteArrayOf(9))
        File(dir, DiskSapStaticRepository.FILE_NAME + ".tmp").writeBytes(byteArrayOf(9))
        val repo = repo { error("unwrap not needed") }
        assertTrue(idFile().isFile)

        repo.wipe()

        // No-residue forget: the live document AND every archive/.tmp sibling are gone.
        assertFalse(idFile().isFile)
        assertTrue("corrupt-archive siblings must be swept", corruptSiblings().isEmpty())
        assertFalse(File(dir, DiskSapStaticRepository.FILE_NAME + ".tmp").exists())
    }
}
