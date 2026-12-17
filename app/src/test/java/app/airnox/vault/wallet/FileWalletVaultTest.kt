package app.airnox.vault.wallet

import app.airnox.vault.crypto.HardwareEnvelope
import app.airnox.vault.crypto.HardwareEnvelopeLockedException
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec

/** Verifies the file-backed wallet vault persists sealed frames + registry metadata durably (a fresh instance over
 * the same directory reads them back), so the "provisioned" signal survives a process restart. */
class FileWalletVaultTest {
    private lateinit var dir: File

    @Before
    fun setup() {
        dir = File.createTempFile("walletvault", "").apply { delete(); mkdirs() }
    }

    @After
    fun cleanup() {
        dir.setWritable(true)
        dir.deleteRecursively()
    }

    private val seal = JceSeal()

    private fun newVault() = FileWalletVault(dir, seal)

    /** [app.airnox.vault.crypto.HardwareKekEnvelope]'s layout in software: version(1) || iv(12) || ct||tag, AD = header. */
    private class JceSeal : HardwareEnvelope {
        var locked = false
        private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

        override fun wrap(plaintext: ByteArray): ByteArray {
            if (locked) throw HardwareEnvelopeLockedException("test: locked")
            val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key) }
            val header = byteArrayOf(1) + c.iv
            c.updateAAD(header)
            return header + c.doFinal(plaintext)
        }

        override fun unwrap(wrapped: ByteArray): ByteArray {
            if (locked) throw HardwareEnvelopeLockedException("test: locked")
            require(wrapped.size >= 29 && wrapped[0] == 1.toByte()) { "test: malformed" }
            val c = Cipher.getInstance("AES/GCM/NoPadding")
                .apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, wrapped.copyOfRange(1, 13))) }
            c.updateAAD(wrapped, 0, 13)
            return c.doFinal(wrapped, 13, wrapped.size - 13)
        }
    }

    private fun contains(haystack: ByteArray, needle: String): Boolean =
        String(haystack, Charsets.ISO_8859_1).contains(String(needle.toByteArray(Charsets.UTF_8), Charsets.ISO_8859_1))

    @Test
    fun `the record on disk holds neither the name nor the seed mode in the clear`() {
        newVault().add("aaaa1111aaaa1111", "Savings \u0416", "Raw HD seed", byteArrayOf(1, 2, 3))
        newVault().rename("aaaa1111aaaa1111", "Renamed Cold")

        val record = File(dir, "aaaa1111aaaa1111.meta").readBytes()
        assertFalse(contains(record, "Savings"))
        assertFalse(contains(record, "Renamed Cold"))
        assertFalse(contains(record, "Raw HD seed"))
        seal.unwrap(record) // the envelope's own output
        assertEquals(listOf("Renamed Cold"), newVault().entries().map { it.name })
    }

    @Test
    fun `a record that does not open is not listed, and a locked one is not read as absent`() {
        val vault = newVault()
        vault.add("aaaa1111aaaa1111", "A", "BIP-39", byteArrayOf(1))
        vault.add("bbbb2222bbbb2222", "B", "BIP-39", byteArrayOf(2))
        val record = File(dir, "aaaa1111aaaa1111.meta")
        val tampered = record.readBytes().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
        record.writeBytes(tampered)

        assertEquals(listOf("B"), newVault().entries().map { it.name })
        assertNull("a record that does not open is not rewritten from a guess", newVault().rename("aaaa1111aaaa1111", "X"))
        assertArrayEquals(tampered, record.readBytes())

        seal.locked = true
        assertThrows(HardwareEnvelopeLockedException::class.java) { newVault().entries() }
    }

    @Test
    fun `a record moved over another wallet's does not name that wallet`() {
        val vault = newVault()
        vault.add("aaaa1111aaaa1111", "A", "BIP-39", byteArrayOf(1))
        vault.add("bbbb2222bbbb2222", "B", "TON", byteArrayOf(2))
        File(dir, "aaaa1111aaaa1111.meta").copyTo(File(dir, "bbbb2222bbbb2222.meta"), overwrite = true)

        assertEquals(listOf("aaaa1111aaaa1111"), newVault().entries().map { it.id })
        assertNull(newVault().rename("bbbb2222bbbb2222", "X"))
    }

    @Test
    fun `the frame and the record are owner-only and leave no temporary file`() {
        val vault = newVault()
        val ownerOnly = setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE)
        fun assertOwnerOnly(step: String) {
            for (name in listOf("aaaa1111aaaa1111.swks", "aaaa1111aaaa1111.meta")) {
                assertEquals("$step $name", ownerOnly, Files.getPosixFilePermissions(File(dir, name).toPath()))
            }
            assertEquals(step, emptyList<String>(), dir.list()!!.filter { it.endsWith(".tmp") })
        }
        vault.add("aaaa1111aaaa1111", "A", "BIP-39", byteArrayOf(1))
        assertOwnerOnly("add")
        vault.rename("aaaa1111aaaa1111", "B")
        assertOwnerOnly("rename")
    }

    @Test
    fun `remove takes an interrupted write's temporary files with it`() {
        val vault = newVault()
        vault.add("aaaa1111aaaa1111", "A", "BIP-39", byteArrayOf(1))
        File(dir, "aaaa1111aaaa1111.swks.tmp").writeBytes(byteArrayOf(9))
        File(dir, "aaaa1111aaaa1111.meta.tmp").writeBytes(byteArrayOf(9))

        vault.remove("aaaa1111aaaa1111")

        assertEquals(emptyList<String>(), dir.list()!!.toList())
    }

    @Test
    fun `a stuck leftover keeps the wallet listed, after a restart too, and the remove can be tried again`() {
        for (leftover in listOf("aaaa1111aaaa1111.swks.tmp", "aaaa1111aaaa1111.meta.tmp")) {
            val vault = newVault()
            vault.add("aaaa1111aaaa1111", "A", "BIP-39", byteArrayOf(1))
            // A non-empty directory under a temporary's name: the sweep cannot unlink it.
            val stuck = File(dir, leftover)
            assertTrue(stuck.mkdir())
            File(stuck, "held").writeBytes(byteArrayOf(9))

            assertThrows(java.io.IOException::class.java) { vault.remove("aaaa1111aaaa1111") }
            assertTrue("$leftover: the frame stays", File(dir, "aaaa1111aaaa1111.swks").isFile)
            assertTrue("$leftover: the record stays", File(dir, "aaaa1111aaaa1111.meta").isFile)
            assertEquals(
                "$leftover: a fresh vault on the same directory still lists the wallet",
                listOf("aaaa1111aaaa1111"),
                newVault().entries().map { it.id },
            )

            stuck.deleteRecursively()
            vault.remove("aaaa1111aaaa1111")
            assertEquals(emptyList<String>(), dir.list()!!.toList())
        }
    }

    @Test
    fun `a record that cannot be sealed writes nothing`() {
        seal.locked = true
        assertThrows(HardwareEnvelopeLockedException::class.java) {
            newVault().add("aaaa1111aaaa1111", "A", "BIP-39", byteArrayOf(1))
        }
        assertEquals(emptyList<String>(), dir.list()!!.toList())
    }

    @Test
    fun `a failed record write keeps the wallet that was there`() {
        // The record's directory entry cannot be replaced: the rename fails, and the old frame and record stay.
        val vault = newVault()
        vault.add("aaaa1111aaaa1111", "A", "BIP-39", byteArrayOf(1))
        dir.setWritable(false)
        try {
            assertThrows(java.io.IOException::class.java) { vault.rename("aaaa1111aaaa1111", "B") }
        } finally {
            dir.setWritable(true)
        }
        assertEquals(listOf("A"), newVault().entries().map { it.name })
    }

    @Test
    fun `add persists and a fresh vault reads it back`() {
        val writer = newVault()
        val a = writer.add("aaaa1111aaaa1111", "Wallet 1", "BIP-39", byteArrayOf(1, 2, 3))
        val b = writer.add("bbbb2222bbbb2222", "Cold", "Raw HD seed", byteArrayOf(9))

        val reader = newVault() // a brand-new instance sees only what is on disk
        val entries = reader.entries()

        assertEquals(2, entries.size)
        assertEquals(setOf("Wallet 1", "Cold"), entries.map { it.name }.toSet())
        assertEquals("Raw HD seed", entries.single { it.id == b.id }.seedModeLabel)
        assertArrayEquals(byteArrayOf(1, 2, 3), reader.sealedSeed(a.id))
        assertArrayEquals(byteArrayOf(9), reader.sealedSeed(b.id))
    }

    @Test
    fun `remove deletes the frame and metadata durably`() {
        val vault = newVault()
        val a = vault.add("aaaa1111aaaa1111", "A", "BIP-39", byteArrayOf(1))

        vault.remove(a.id)

        assertTrue(vault.entries().isEmpty())
        assertNull(vault.sealedSeed(a.id))
        assertTrue(newVault().entries().isEmpty()) // and on disk
    }

    @Test
    fun `a name with newlines and quotes round-trips`() {
        val vault = newVault()
        val name = "My\nWallet \"x\" 42"
        val a = vault.add("cccc3333cccc3333", name, "BIP-39", byteArrayOf(7))

        assertEquals(name, newVault().entries().single { it.id == a.id }.name)
    }

    @Test
    fun `unknown id yields a null sealed seed`() {
        assertNull(newVault().sealedSeed("deadbeefdeadbeef"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `add rejects an id that is not a safe hex filename`() {
        // A malformed id must never escape the vault directory (path traversal); fail closed.
        newVault().add("../escape", "Evil", "BIP-39", byteArrayOf(1))
    }

    @Test
    fun `re-adding the same id overwrites in place, not duplicates`() {
        // A deterministic wallet id (`wi:`) means re-importing the same wallet is the same entry; the vault
        // updates it in place rather than accumulating duplicates, and the latest frame/metadata wins.
        val vault = newVault()
        vault.add("aaaa1111aaaa1111", "First", "BIP-39", byteArrayOf(1))
        vault.add("aaaa1111aaaa1111", "Second", "Raw HD seed", byteArrayOf(2, 3))

        val fresh = newVault()
        assertEquals(1, fresh.entries().size)
        assertEquals("Second", fresh.entries().single().name)
        assertArrayEquals(byteArrayOf(2, 3), fresh.sealedSeed("aaaa1111aaaa1111"))
    }

    @Test
    fun `rename rewrites the name and leaves the sealed frame alone`() {
        // ⚠ THE FRAME'S MTIME IS THE CREATION ORDER. Re-sealing on a rename would move the renamed wallet
        // to the end of every list on the device, and would raise a biometric prompt for an
        // operation that never touches the seed.
        val vault = newVault()
        vault.add("aaaa1111aaaa1111", "First", "BIP-39", byteArrayOf(1, 2, 3))
        Thread.sleep(1_100) // filesystem mtime granularity: make the two frames genuinely orderable
        vault.add("bbbb2222bbbb2222", "Second", "Raw HD seed", byteArrayOf(9))
        val frame = File(dir, "aaaa1111aaaa1111.swks")
        val frameMtime = frame.lastModified()
        val frameBytes = frame.readBytes()

        val renamed = vault.rename("aaaa1111aaaa1111", "Renamed")

        assertEquals("Renamed", renamed?.name)
        assertEquals("the seed mode is not the caller's to change", "BIP-39", renamed?.seedModeLabel)
        assertEquals(frameMtime, frame.lastModified())
        assertArrayEquals(frameBytes, frame.readBytes())

        val reader = newVault()
        assertEquals(listOf("Renamed", "Second"), reader.entries().map { it.name })
        assertArrayEquals(byteArrayOf(1, 2, 3), reader.sealedSeed("aaaa1111aaaa1111"))
    }

    @Test
    fun `a name may be anything, including newlines`() {
        // The record is `id\nseedMode\n<the rest>`, so the name owns everything past the second newline.
        // That is what lets a name carry any character at all — and it is why the reader must split on the
        // first two newlines rather than on every one.
        val vault = newVault()
        vault.add("aaaa1111aaaa1111", "First", "BIP-39", byteArrayOf(1))
        vault.rename("aaaa1111aaaa1111", "Line one\nline two \u2014 \ud83e\ude99")

        assertEquals("Line one\nline two \u2014 \ud83e\ude99", newVault().entries().single().name)
    }

    @Test
    fun `renaming a wallet this device does not hold changes nothing`() {
        val vault = newVault()
        vault.add("aaaa1111aaaa1111", "First", "BIP-39", byteArrayOf(1))

        assertNull(vault.rename("cccc3333cccc3333", "Nope"))
        assertNull("a malformed id must not become a path", vault.rename("../../peers", "Nope"))
        assertEquals(listOf("First"), newVault().entries().map { it.name })
    }

    // A wallet's files as a record written without the cold flag left them: `<id>\n<seed mode>\n<name>`.
    private fun writeRecordText(id: String, text: String) {
        File(dir, "$id.swks").writeBytes(byteArrayOf(9))
        File(dir, "$id.meta").writeBytes(seal.wrap(text.toByteArray(Charsets.UTF_8)))
    }

    @Test
    fun `a record without the cold flag reads hot with its exact name`() {
        val names = listOf("Main", "", "a\nb", "v2", "v2\nx", "cold", "x\ncold\ny", "hot\nName", "Ж ​\t\r")
        names.forEachIndexed { i, name ->
            val id = "dddd0000dddd000$i"
            writeRecordText(id, "$id\nBIP-39\n$name")
            assertEquals(VaultEntry(id, name, "BIP-39", cold = false), newVault().entries().single { it.id == id })
        }
    }

    @Test
    fun `a cold and a hot wallet round-trip, through a rename and a mark too`() {
        val vault = newVault()
        vault.add("eeee0000eeee0001", "Cold\nkeeper", "BIP-39", byteArrayOf(1), cold = true)
        vault.add("eeee0000eeee0002", "v2\nhot", "Raw HD seed", byteArrayOf(2), cold = false)
        assertEquals(
            listOf(
                VaultEntry("eeee0000eeee0001", "Cold\nkeeper", "BIP-39", cold = true),
                VaultEntry("eeee0000eeee0002", "v2\nhot", "Raw HD seed", cold = false),
            ),
            newVault().entries().sortedBy { it.id },
        )
        assertEquals(true, newVault().rename("eeee0000eeee0001", "Renamed")?.cold)
        assertEquals(VaultEntry("eeee0000eeee0002", "v2\nhot", "Raw HD seed", cold = true), vault.setCold("eeee0000eeee0002", true))
        assertEquals(VaultEntry("eeee0000eeee0001", "Renamed", "BIP-39", cold = false), vault.setCold("eeee0000eeee0001", false))
        assertEquals(mapOf("eeee0000eeee0001" to false, "eeee0000eeee0002" to true), newVault().entries().associate { it.id to it.cold })
    }

    @Test
    fun `marking a wallet cold rewrites its record only, and an unknown one changes nothing`() {
        val vault = newVault()
        vault.add("eeee1111eeee1111", "Main", "BIP-39", byteArrayOf(7, 7))
        val frame = File(dir, "eeee1111eeee1111.swks")
        frame.setLastModified(1_000_000_000L)
        vault.setCold("eeee1111eeee1111", true)
        assertEquals(1_000_000_000L, frame.lastModified())
        assertArrayEquals(byteArrayOf(7, 7), frame.readBytes())
        assertNull(vault.setCold("cccc3333cccc3333", true))
        assertNull(vault.setCold("../../peers", true))
    }

    @Test
    fun `a malformed record with the cold flag is refused`() {
        val bad = listOf(
            "v2\n%s\nBIP-39\nwarm\nName", // neither hot nor cold
            "v2\n%s\nBIP-39\nhot", // no name line
            "v2\n%s\n\nhot\nName", // no seed mode
            "v2\ncccc3333cccc3333\nBIP-39\nhot\nName", // another wallet's
            "v2\n%s\nBIP-39\nCOLD\nName",
            "v3\n%s\nBIP-39\nhot\nName",
        )
        bad.forEachIndexed { i, text ->
            val id = "ffff0000ffff000$i"
            writeRecordText(id, text.format(id))
            assertTrue("refused: $text", newVault().entries().none { it.id == id })
        }
        writeRecordText("ffff1111ffff1111", "v2\nffff1111ffff1111\nBIP-39\ncold\nName")
        assertEquals(VaultEntry("ffff1111ffff1111", "Name", "BIP-39", cold = true), newVault().entries().single())
    }
}
