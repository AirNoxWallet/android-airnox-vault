package app.airnox.vault.wallet

import app.airnox.vault.crypto.HardwareEnvelopeLockedException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SessionAddressBooksTest {

    /** A repository whose documents are [documents] (an absent key: never written) and whose [failing] ids throw. */
    private class FakeRepository(
        private val documents: Map<String, ByteArray>,
        private val failing: Map<String, Exception> = emptyMap(),
    ) : AddressMetaRepository {
        override fun loadDocument(walletId: String): ByteArray? {
            failing[walletId]?.let { throw it }
            return documents[walletId]
        }

        override fun load(walletId: String): NativeAddressBook? = throw UnsupportedOperationException()
        override fun save(walletId: String, book: NativeAddressBook) = throw UnsupportedOperationException()
        override fun quarantineIfCorrupt(walletId: String): Boolean = throw UnsupportedOperationException()
        override fun wipe(walletId: String) = throw UnsupportedOperationException()
    }

    private val stored = """{"addresses":[],"labels":[{"id":"savings","name":"Savings","color":"teal"}]}""".toByteArray()

    @Test
    fun `a stored book is served as the repository authenticates it`() {
        val repo = FakeRepository(mapOf("aaaa0000aaaa0001" to stored))
        assertArrayEquals(stored, SessionAddressBooks.documentFor(repo, "aaaa0000aaaa0001"))
    }

    @Test
    fun `a book never written is an empty document, not an unreadable one`() {
        val repo = FakeRepository(emptyMap())
        assertArrayEquals(ByteArray(0), SessionAddressBooks.documentFor(repo, "aaaa0000aaaa0001"))
    }

    @Test
    fun `a book that cannot be read is null`() {
        val repo = FakeRepository(
            emptyMap(),
            mapOf(
                "aaaa0000aaaa0001" to HardwareEnvelopeLockedException("locked"),
                "aaaa0000aaaa0002" to java.io.IOException("read failed"),
                "aaaa0000aaaa0003" to IllegalArgumentException("corrupt"),
            ),
        )
        assertNull("a locked envelope", SessionAddressBooks.documentFor(repo, "aaaa0000aaaa0001"))
        assertNull("an I/O fault", SessionAddressBooks.documentFor(repo, "aaaa0000aaaa0002"))
        assertNull("a corrupt document", SessionAddressBooks.documentFor(repo, "aaaa0000aaaa0003"))
    }

    @Test
    fun `nothing attached serves nothing`() {
        assertNull(SessionAddressBooks.documentFor(null, "aaaa0000aaaa0001"))
    }
}
