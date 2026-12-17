package app.airnox.vault.wallet

import app.airnox.vault.crypto.HardwareEnvelopeLockedException
import app.airnox.vault.wallet.NativeContactBook.Contact
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The contact stores' holder, the paths of a store that never reach the native book, and the refusal codes: what
 * a JVM can check without libairnox_vault.so. */
class ContactStoresTest {

    private val wi = "aaaa1111aaaa1111"
    private val alice = Contact(address = "0x52908400098527886E0F7030069857D2E4169EE7", title = "Alice")

    /** A repository that records what it was asked and reads every document as locked. */
    private class LockedRepository : ContactBookRepository {
        val calls = mutableListOf<String>()
        override fun load(walletId: String): NativeContactBook? {
            calls += "load:$walletId"
            throw HardwareEnvelopeLockedException("locked")
        }
        override fun save(walletId: String, book: NativeContactBook) { calls += "save:$walletId" }
        override fun quarantineIfCorrupt(walletId: String): Boolean { calls += "quarantine:$walletId"; return false }
        override fun wipe(walletId: String) { calls += "wipe:$walletId" }
    }

    @After
    fun detach() = ContactStores.detach()

    @Test
    fun `with nothing attached a wallet's store reads empty and saves nothing`() = runBlocking {
        val store = ContactStores.of(wi)
        assertSame(NoContacts, store)
        assertEquals(emptyList<Contact>(), store.contacts())
        assertEquals(null, store.find(alice.address))
        assertEquals(ContactWrite.NotSaved, store.add(alice))
        assertEquals(ContactWrite.NotSaved, store.update(alice.address, alice))
        assertEquals(ContactWrite.NotSaved, store.remove(alice.address))
    }

    @Test
    fun `one store per wallet, kept until the wallet is forgotten`() {
        val repo = LockedRepository()
        ContactStores.attach(repo, log = {})
        val first = ContactStores.of(wi)
        assertTrue(first is DeviceContactStore)
        assertSame(first, ContactStores.of(wi))
        assertNotSame(first, ContactStores.of("bbbb2222bbbb2222"))

        ContactStores.forget(wi)

        assertEquals(listOf("wipe:$wi"), repo.calls)
        assertNotSame("a forgotten wallet's store is not handed out again", first, ContactStores.of(wi))
    }

    @Test
    fun `a store held across its wallet's forget can no longer write`() = runBlocking {
        // The forget's guarantee against a screen that kept its reference: no write may put the document back.
        val repo = LockedRepository()
        ContactStores.attach(repo, log = {})
        val held = ContactStores.of(wi)
        ContactStores.forget(wi)
        repo.calls.clear()

        assertEquals(ContactWrite.NotSaved, held.add(alice))
        assertEquals(ContactWrite.NotSaved, held.remove(alice.address))
        assertEquals(emptyList<Contact>(), held.contacts())
        assertEquals(emptyList<String>(), repo.calls)
    }

    @Test
    fun `a wipe that fails is logged and the forget goes on`() {
        val logged = mutableListOf<String>()
        ContactStores.attach(
            object : ContactBookRepository by LockedRepository() {
                override fun wipe(walletId: String) = throw java.io.IOException("busy")
            },
            log = { logged += it },
        )
        ContactStores.of(wi)
        ContactStores.forget(wi)
        assertEquals(1, logged.size)
        assertTrue(logged.single().contains("IOException"))
    }

    @Test
    fun `a re-attach drops the cached stores`() {
        ContactStores.attach(LockedRepository(), log = {})
        val first = ContactStores.of(wi)
        ContactStores.attach(LockedRepository(), log = {})
        assertNotSame(first, ContactStores.of(wi))
    }

    @Test
    fun `a locked book answers a write with NotSaved and a read with the lock`() = runBlocking {
        // Locked is not corrupt: nothing is quarantined, the read throws for the caller to retry, a write says so.
        val repo = LockedRepository()
        val logged = mutableListOf<String>()
        val store = DeviceContactStore(wi, repo, log = { logged += it })

        assertEquals(ContactWrite.NotSaved, store.add(alice))
        assertThrows(HardwareEnvelopeLockedException::class.java) { runBlocking { store.contacts() } }
        assertTrue(repo.calls.none { it.startsWith("quarantine") || it.startsWith("save") })
        assertEquals(1, logged.size)
    }

    @Test
    fun `every refusal code reads back as its refusal`() {
        val codes = ContactRefusal.entries.map { it.code }
        assertEquals((0..12).toList(), codes)
        for (r in ContactRefusal.entries) assertSame(r, ContactRefusal.fromCode(r.code))
    }

    @Test
    fun `a code no build answers is a fault, never a refusal or an accept`() {
        assertThrows(IllegalStateException::class.java) { ContactRefusal.fromCode(13) }
        assertThrows(IllegalStateException::class.java) { ContactRefusal.fromCode(-1) }
    }
}
