package app.airnox.vault.ui.contacts

import app.airnox.vault.R
import app.airnox.vault.crypto.HardwareEnvelopeLockedException
import app.airnox.vault.text.UiMessage
import app.airnox.vault.wallet.ContactFamilies
import app.airnox.vault.wallet.ContactRefusal
import app.airnox.vault.wallet.ContactStore
import app.airnox.vault.wallet.ContactWrite
import app.airnox.vault.wallet.NativeContactBook.Contact
import app.airnox.vault.wallet.NativeContactBook.Limits
import app.airnox.vault.wallet.NoContacts
import app.airnox.vault.wallet.ScannedContact
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The address book's controller over in-memory books: which book shows, the entry page's checks, a new entry written to
 * every chosen wallet or to none, an edit, the delete behind its question, each refusal's words, a book that cannot be
 * read, the scanned contact taken once, and one write at a time. */
class ContactsControllerTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After
    fun end() = scope.cancel()

    /** A wallet's book in memory, answering as the sealed one does. */
    private class Book : ContactStore {
        val entries = mutableListOf<Contact>()
        var readFault: Exception? = null
        var writeFault: Exception? = null
        var answer: ContactWrite? = null
        var gate: CompletableDeferred<Unit>? = null
        var writes = 0

        private fun at(address: String) = entries.indexOfFirst { it.address.equals(address, ignoreCase = true) }

        override suspend fun contacts(): List<Contact> {
            readFault?.let { throw it }
            return entries.toList()
        }

        override suspend fun find(address: String): Contact? {
            readFault?.let { throw it }
            return entries.getOrNull(at(address))
        }

        private suspend fun write(change: () -> ContactRefusal): ContactWrite {
            gate?.await()
            writes++
            writeFault?.let { throw it }
            answer?.let { return it }
            val refusal = change()
            return if (refusal == ContactRefusal.None) ContactWrite.Saved else ContactWrite.Refused(refusal)
        }

        override suspend fun add(contact: Contact): ContactWrite = write {
            if (at(contact.address) >= 0) ContactRefusal.Duplicate else ContactRefusal.None.also { entries += contact }
        }

        override suspend fun update(address: String, contact: Contact): ContactWrite = write {
            val index = at(address)
            val other = at(contact.address)
            when {
                index < 0 -> ContactRefusal.NotFound
                other >= 0 && other != index -> ContactRefusal.Duplicate
                else -> ContactRefusal.None.also { entries[index] = contact }
            }
        }

        override suspend fun remove(address: String): ContactWrite = write {
            val index = at(address)
            if (index < 0) ContactRefusal.NotFound else ContactRefusal.None.also { entries.removeAt(index) }
        }
    }

    private inner class Rig(
        wallets: List<ContactWallet> = listOf(MAIN, SAVINGS),
        preferred: String? = null,
        scanned: ScannedContact? = null,
        perWallet: Int = 1000,
    ) : ContactsSeams {
        val books = mutableMapOf(MAIN.id to Book(), SAVINGS.id to Book())
        val list = MutableStateFlow(wallets)
        var held = scanned
        var backs = 0
        var scans = 0

        override val wallets get() = list
        override val preferredWalletId: String? = preferred
        override val families = ContactFamilies { address -> EVM.takeIf { address.trim().startsWith("0x") } }
        override val limits = Limits(titleMaxChars = 32, notesMaxChars = 255, addressMaxLength = 128, perWallet = perWallet)

        override fun store(walletId: String): ContactStore = books[walletId] ?: NoContacts

        override fun takeScanned(): ScannedContact? = held.also { held = null }

        override fun scan() {
            scans++
        }

        override fun back() {
            backs++
        }

        val controller by lazy { ContactsController(this, scope, Dispatchers.Unconfined) }
        val state get() = controller.state.value
        val form get() = checkNotNull(state.form) { "no entry page is open" }

        fun fill(address: String = ALICE, title: String = "Alice") {
            controller.address(address)
            controller.title(title)
        }
    }

    private fun words(message: UiMessage?): Int? = (message as? UiMessage.Words)?.id

    @Test
    fun `the book of the wallet the address section last showed opens, by title`() {
        val rig = Rig(preferred = SAVINGS.id)
        rig.books.getValue(SAVINGS.id).entries += listOf(Contact(BOB, "bob"), Contact(ALICE, "Alice"), Contact(CAROL, "Carol"))
        assertEquals(SAVINGS.id, rig.state.walletId)
        assertEquals(listOf("Alice", "bob", "Carol"), rig.state.contacts.map { it.title })
        assertFalse(rig.state.reading)
        assertFalse(rig.state.unreadable)
    }

    @Test
    fun `a preferred wallet this phone does not hold gives the first wallet's book`() {
        val rig = Rig(preferred = "ffff0000ffff0000")
        assertEquals(MAIN.id, rig.state.walletId)
        assertEquals(MAIN, rig.state.wallet)
    }

    @Test
    fun `choosing another wallet shows its book and a wallet not held changes nothing`() {
        val rig = Rig()
        rig.books.getValue(SAVINGS.id).entries += Contact(BOB, "Bob")
        assertTrue(rig.state.contacts.isEmpty())
        rig.controller.chooseWallet(SAVINGS.id)
        assertEquals(listOf("Bob"), rig.state.contacts.map { it.title })
        rig.controller.chooseWallet("ffff0000ffff0000")
        assertEquals(SAVINGS.id, rig.state.walletId)
    }

    @Test
    fun `a phone with no wallet shows no book and opens no entry page`() {
        val rig = Rig(wallets = emptyList())
        assertNull(rig.state.walletId)
        assertFalse(rig.state.reading)
        rig.controller.add()
        assertNull(rig.state.form)
    }

    @Test
    fun `save waits for an address a family reads, a name and a wallet`() {
        val rig = Rig()
        rig.controller.add()
        assertEquals(setOf(MAIN.id), rig.form.wallets)
        assertFalse(rig.form.canSave)
        rig.controller.title("Alice")
        assertFalse("no address yet", rig.form.canSave)
        rig.controller.address("not an address")
        assertNull(rig.form.chainKey)
        assertFalse(rig.form.canSave)
        rig.controller.address(ALICE)
        assertEquals(EVM, rig.form.chainKey)
        assertTrue(rig.form.canSave)
        rig.controller.title("   ")
        assertFalse("a blank name", rig.form.canSave)
        rig.controller.title("Alice")
        rig.controller.toggleWallet(MAIN.id)
        assertFalse("no wallet chosen", rig.form.canSave)
        rig.controller.save()
        assertEquals(0, rig.books.getValue(MAIN.id).writes)
    }

    @Test
    fun `a new contact is stored in the shown wallet, the page closes and the list shows it`() {
        val rig = Rig()
        rig.controller.add()
        rig.fill()
        rig.controller.notes("Rent")
        rig.controller.color("#2196F3")
        rig.controller.icon("beer")
        rig.controller.save()
        assertNull(rig.state.form)
        val stored = Contact(ALICE, "Alice", "Rent", "#2196F3", "beer")
        assertEquals(listOf(stored), rig.books.getValue(MAIN.id).entries)
        assertEquals(listOf(stored), rig.state.contacts)
        assertTrue(rig.books.getValue(SAVINGS.id).entries.isEmpty())
    }

    @Test
    fun `the address is stored trimmed`() {
        val rig = Rig()
        rig.controller.add()
        rig.fill(address = "  $ALICE \n")
        rig.controller.save()
        assertEquals(ALICE, rig.books.getValue(MAIN.id).entries.single().address)
    }

    @Test
    fun `picking the colour or the icon already picked drops it`() {
        val rig = Rig()
        rig.controller.add()
        rig.controller.color("#2196F3")
        rig.controller.icon("beer")
        rig.controller.color("#F44336")
        assertEquals("#F44336", rig.form.color)
        rig.controller.color("#F44336")
        rig.controller.icon("beer")
        assertEquals("", rig.form.color)
        assertEquals("", rig.form.icon)
    }

    @Test
    fun `a new contact goes to every chosen wallet`() {
        val rig = Rig()
        rig.controller.add()
        rig.fill()
        rig.controller.toggleWallet(SAVINGS.id)
        rig.controller.save()
        assertNull(rig.state.form)
        assertEquals(1, rig.books.getValue(MAIN.id).entries.size)
        assertEquals(1, rig.books.getValue(SAVINGS.id).entries.size)
    }

    @Test
    fun `a wallet that already holds the address stops the entry before any wallet is written`() {
        val rig = Rig()
        rig.books.getValue(SAVINGS.id).entries += Contact(ALICE.lowercase(), "Old")
        rig.controller.add()
        rig.fill()
        rig.controller.toggleWallet(SAVINGS.id)
        rig.controller.save()
        assertEquals(UiMessage.of(R.string.contacts_problem_duplicate, SAVINGS.name), rig.form.problem)
        assertFalse(rig.form.saving)
        assertEquals(0, rig.books.getValue(MAIN.id).writes)
        assertTrue(rig.books.getValue(MAIN.id).entries.isEmpty())
    }

    @Test
    fun `a full book stops the entry and names its wallet`() {
        val rig = Rig(perWallet = 1)
        rig.books.getValue(MAIN.id).entries += Contact(BOB, "Bob")
        rig.controller.add()
        rig.fill()
        rig.controller.save()
        assertEquals(UiMessage.of(R.string.contacts_problem_full, MAIN.name), rig.form.problem)
        assertEquals(0, rig.books.getValue(MAIN.id).writes)
    }

    @Test
    fun `each refusal of the book has its own words and keeps the page`() {
        val expected = mapOf(
            ContactRefusal.BadAddress to R.string.contacts_problem_address,
            ContactRefusal.EmptyTitle to R.string.contacts_problem_title_empty,
            ContactRefusal.TitleTooLong to R.string.contacts_problem_title_long,
            ContactRefusal.NotesTooLong to R.string.contacts_problem_notes_long,
            ContactRefusal.BadTitle to R.string.contacts_problem_text,
            ContactRefusal.BadNotes to R.string.contacts_problem_text,
            ContactRefusal.Duplicate to R.string.contacts_problem_duplicate,
            ContactRefusal.BookFull to R.string.contacts_problem_full,
            ContactRefusal.NotFound to R.string.contacts_problem_gone,
            ContactRefusal.BadColor to R.string.contacts_problem_not_saved,
            ContactRefusal.BadIcon to R.string.contacts_problem_not_saved,
            ContactRefusal.BadWalletId to R.string.contacts_problem_not_saved,
        )
        assertEquals("every refusal but None", ContactRefusal.entries.toSet() - ContactRefusal.None, expected.keys)
        for ((refusal, id) in expected) {
            val rig = Rig()
            rig.books.getValue(MAIN.id).answer = ContactWrite.Refused(refusal)
            rig.controller.add()
            rig.fill()
            rig.controller.save()
            assertEquals("$refusal", id, words(rig.form.problem))
            assertFalse("$refusal", rig.form.saving)
        }
    }

    @Test
    fun `a write that is not stored, or a store that throws, says so and keeps the page`() {
        val notSaved = Rig()
        notSaved.books.getValue(MAIN.id).answer = ContactWrite.NotSaved
        notSaved.controller.add()
        notSaved.fill()
        notSaved.controller.save()
        assertEquals(R.string.contacts_problem_not_saved, words(notSaved.form.problem))

        val thrown = Rig()
        thrown.books.getValue(MAIN.id).writeFault = HardwareEnvelopeLockedException("locked")
        thrown.controller.add()
        thrown.fill()
        thrown.controller.save()
        assertEquals(R.string.contacts_problem_not_saved, words(thrown.form.problem))
        assertFalse(thrown.form.saving)
    }

    @Test
    fun `an edit changes the entry in place and a changed field clears the last problem`() {
        val rig = Rig()
        val book = rig.books.getValue(MAIN.id)
        book.entries += listOf(Contact(ALICE, "Alice", "Rent", "#2196F3", "beer"), Contact(BOB, "Bob"))
        rig.controller.chooseWallet(SAVINGS.id)
        rig.controller.chooseWallet(MAIN.id)
        rig.controller.open(ALICE)
        assertEquals(ALICE, rig.form.editing)
        assertEquals("Rent", rig.form.notes)
        assertEquals(EVM, rig.form.chainKey)
        rig.controller.address(BOB)
        rig.controller.save()
        assertEquals(R.string.contacts_problem_duplicate, words(rig.form.problem))
        rig.controller.address(CAROL)
        assertNull(rig.form.problem)
        rig.controller.title("Alice K")
        rig.controller.save()
        assertNull(rig.state.form)
        assertEquals(Contact(CAROL, "Alice K", "Rent", "#2196F3", "beer"), book.entries.first())
        assertEquals(2, book.entries.size)
    }

    @Test
    fun `an edit cannot change its wallets`() {
        val rig = Rig()
        rig.books.getValue(MAIN.id).entries += Contact(ALICE, "Alice")
        rig.controller.retry()
        rig.controller.open(ALICE)
        rig.controller.toggleWallet(SAVINGS.id)
        assertTrue(rig.form.wallets.isEmpty())
        assertTrue(rig.form.canSave)
    }

    @Test
    fun `delete asks first, and only an asked delete removes the entry`() {
        val rig = Rig()
        val book = rig.books.getValue(MAIN.id)
        book.entries += Contact(ALICE, "Alice")
        rig.controller.retry()
        rig.controller.open(ALICE)
        rig.controller.delete()
        assertEquals("not asked: nothing written", 0, book.writes)
        rig.controller.askDelete()
        assertTrue(rig.form.deleteAsked)
        rig.controller.cancelDelete()
        assertFalse(rig.form.deleteAsked)
        rig.controller.delete()
        assertEquals(0, book.writes)
        rig.controller.askDelete()
        rig.controller.delete()
        assertNull(rig.state.form)
        assertTrue(book.entries.isEmpty())
        assertTrue(rig.state.contacts.isEmpty())
    }

    @Test
    fun `a new contact has nothing to delete`() {
        val rig = Rig()
        rig.controller.add()
        rig.controller.askDelete()
        assertFalse(rig.form.deleteAsked)
    }

    @Test
    fun `deleting an entry that is already gone closes the page`() {
        val rig = Rig()
        val book = rig.books.getValue(MAIN.id)
        book.entries += Contact(ALICE, "Alice")
        rig.controller.retry()
        rig.controller.open(ALICE)
        book.entries.clear()
        rig.controller.askDelete()
        rig.controller.delete()
        assertNull(rig.state.form)
    }

    @Test
    fun `back closes the delete question, then the page, then leaves the screen`() {
        val rig = Rig()
        rig.books.getValue(MAIN.id).entries += Contact(ALICE, "Alice")
        rig.controller.retry()
        rig.controller.open(ALICE)
        rig.controller.askDelete()
        rig.controller.back()
        assertFalse(rig.form.deleteAsked)
        rig.controller.back()
        assertNull(rig.state.form)
        assertEquals(0, rig.backs)
        rig.controller.back()
        assertEquals(1, rig.backs)
    }

    @Test
    fun `one write at a time, and nothing changes or leaves while it runs`() {
        val rig = Rig()
        val book = rig.books.getValue(MAIN.id)
        val gate = CompletableDeferred<Unit>()
        book.gate = gate
        rig.controller.add()
        rig.fill()
        rig.controller.save()
        assertTrue(rig.form.saving)
        rig.controller.save()
        rig.controller.title("Mallory")
        rig.controller.address(BOB)
        rig.controller.back()
        assertEquals("Alice", rig.form.title)
        assertEquals(ALICE, rig.form.address)
        assertEquals(0, rig.backs)
        gate.complete(Unit)
        assertNull(rig.state.form)
        assertEquals(1, book.writes)
        assertEquals(listOf(Contact(ALICE, "Alice")), book.entries)
    }

    @Test
    fun `a book that cannot be read is said as such, not shown empty, and a retry reads it`() {
        val rig = Rig()
        val book = rig.books.getValue(MAIN.id)
        book.readFault = HardwareEnvelopeLockedException("locked")
        assertTrue(rig.state.unreadable)
        assertFalse(rig.state.reading)
        assertTrue(rig.state.contacts.isEmpty())
        book.readFault = null
        book.entries += Contact(ALICE, "Alice")
        rig.controller.retry()
        assertFalse(rig.state.unreadable)
        assertEquals(1, rig.state.contacts.size)
    }

    @Test
    fun `a scanned contact opens the page filled, once`() {
        val scanned = ScannedContact(ALICE, "Alice", "Rent", "#2196F3", "beer")
        val rig = Rig(scanned = scanned)
        assertTrue(rig.form.scanned)
        assertNull(rig.form.editing)
        assertEquals(ALICE, rig.form.address)
        assertEquals("Rent", rig.form.notes)
        assertEquals("beer", rig.form.icon)
        assertEquals(EVM, rig.form.chainKey)
        assertEquals(setOf(MAIN.id), rig.form.wallets)
        assertNull("taken", rig.held)
        rig.controller.back()
        assertNull(rig.state.form)
        rig.list.value = listOf(MAIN)
        assertNull("not opened again by a later wallet list", rig.state.form)
    }

    @Test
    fun `a scanned contact whose address no family reads cannot be saved`() {
        val rig = Rig(scanned = ScannedContact("bogus", "Alice"))
        assertNull(rig.form.chainKey)
        assertFalse(rig.form.canSave)
    }

    @Test
    fun `a shown wallet that leaves the phone gives way to the first and closes its page`() {
        val rig = Rig(preferred = SAVINGS.id)
        rig.books.getValue(MAIN.id).entries += Contact(BOB, "Bob")
        rig.controller.add()
        assertNotNull(rig.state.form)
        rig.list.value = listOf(MAIN)
        assertEquals(MAIN.id, rig.state.walletId)
        assertNull(rig.state.form)
        assertEquals(listOf("Bob"), rig.state.contacts.map { it.title })
    }

    @Test
    fun `a new entry loses a chosen wallet that leaves the phone`() {
        val rig = Rig()
        rig.controller.add()
        rig.controller.toggleWallet(SAVINGS.id)
        rig.list.value = listOf(MAIN)
        assertEquals(setOf(MAIN.id), rig.form.wallets)
    }

    @Test
    fun `scan leaves for the scan tab`() {
        val rig = Rig()
        rig.controller.scan()
        assertEquals(1, rig.scans)
    }

    private companion object {
        val MAIN = ContactWallet("aaaa1111aaaa1111", "Main")
        val SAVINGS = ContactWallet("bbbb2222bbbb2222", "Savings")
        const val EVM = "nt:evm:ci:1"
        const val ALICE = "0x52908400098527886E0F7030069857D2E4169EE7"
        const val BOB = "0x8617E340B3D01FA5F11F306F4090FD50E238070D"
        const val CAROL = "0xde709f2102306220921060314715629080e2fb77"
    }
}
