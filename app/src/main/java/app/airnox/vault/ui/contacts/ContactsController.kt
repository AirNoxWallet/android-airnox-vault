package app.airnox.vault.ui.contacts

import app.airnox.vault.R
import app.airnox.vault.text.UiMessage
import app.airnox.vault.wallet.ContactFamilies
import app.airnox.vault.wallet.ContactRefusal
import app.airnox.vault.wallet.ContactStore
import app.airnox.vault.wallet.ContactWrite
import app.airnox.vault.wallet.NativeContactBook.Contact
import app.airnox.vault.wallet.NativeContactBook.Limits
import app.airnox.vault.wallet.ScannedContact
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the address book screen reads and asks of its host: the wallets on this phone, the wallet whose book opens
 * first, a wallet's book, an address's family, the contact a scanned code proposed (handed over once), and the ways
 * out to the Scan tab and back. */
interface ContactsSeams {
    val wallets: Flow<List<ContactWallet>>
    val preferredWalletId: String?
    val families: ContactFamilies
    val limits: Limits

    fun store(walletId: String): ContactStore

    fun takeScanned(): ScannedContact?

    fun scan()

    fun back()
}

/** A wallet whose book the screen can show. */
data class ContactWallet(val id: String, val name: String)

/** The entry being added or edited. [id] names this opening of the form; [editing] is the stored address of the entry
 * being changed, null for a new one; [chainKey] a chain of the address's family, null while no family reads the
 * address; [problem] why the last save was refused; [saving] a write under way; [scanned] fields from a scanned code. */
data class ContactForm(
    val id: Int,
    val editing: String?,
    val address: String = "",
    val title: String = "",
    val notes: String = "",
    val color: String = "",
    val icon: String = "",
    val chainKey: String? = null,
    val wallets: Set<String> = emptySet(),
    val problem: UiMessage? = null,
    val saving: Boolean = false,
    val deleteAsked: Boolean = false,
    val scanned: Boolean = false,
) {
    /** Whether Save may be tapped: an address a family reads, a name, a wallet to keep it, and no write under way. */
    val canSave: Boolean
        get() = !saving && chainKey != null && title.isNotBlank() && (editing != null || wallets.isNotEmpty())
}

/** One frame of the screen. [walletId]: the wallet whose book shows, null on a phone with none. [unreadable]: the book
 * could not be read now (a locked device), which is not an empty book. [form]: the entry page, over the list, while
 * one is open. */
data class ContactsState(
    val wallets: List<ContactWallet> = emptyList(),
    val walletId: String? = null,
    val contacts: List<Contact> = emptyList(),
    val reading: Boolean = true,
    val unreadable: Boolean = false,
    val form: ContactForm? = null,
) {
    val wallet: ContactWallet? get() = wallets.firstOrNull { it.id == walletId }
}

/** The address book screen's logic: which wallet's book shows, its entries, and the entry page's add, change and
 * delete, each written through the wallet's [ContactStore] off the main thread, one write at a time. It lives as long
 * as its screen's view. Main thread; the stores and the family check run on [io]. */
class ContactsController(
    private val seams: ContactsSeams,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val mutable = MutableStateFlow(ContactsState())
    val state: StateFlow<ContactsState> = mutable.asStateFlow()

    private var forms = 0
    private var reads = 0
    private var familyCheck: Job? = null

    init {
        scope.launch {
            var first = true
            seams.wallets.collect { wallets ->
                val before = mutable.value.walletId
                mutable.update { it.withWallets(wallets, seams.preferredWalletId.takeIf { first }) }
                if (first || mutable.value.walletId != before) read()
                if (first) seams.takeScanned()?.let(::openScanned)
                first = false
            }
        }
    }

    /** Shows [walletId]'s book. */
    fun chooseWallet(walletId: String) {
        val now = mutable.value
        if (now.walletId == walletId || now.wallets.none { it.id == walletId }) return
        mutable.update { it.copy(walletId = walletId, contacts = emptyList()) }
        read()
    }

    /** Reads the shown book again: the retry of a book that could not be read. */
    fun retry() = read()

    /** Opens the entry page for a new contact of the shown wallet. */
    fun add() {
        val walletId = mutable.value.walletId ?: return
        if (mutable.value.form != null) return
        mutable.update { it.copy(form = ContactForm(id = ++forms, editing = null, wallets = setOf(walletId))) }
    }

    /** Opens the entry page on the shown wallet's entry for [address]. */
    fun open(address: String) {
        val now = mutable.value
        if (now.form != null) return
        val entry = now.contacts.firstOrNull { it.address == address } ?: return
        val form = ContactForm(
            id = ++forms,
            editing = entry.address,
            address = entry.address,
            title = entry.title,
            notes = entry.notes,
            color = entry.color,
            icon = entry.icon,
        )
        mutable.update { it.copy(form = form) }
        checkFamily(form.id, form.address)
    }

    fun address(text: String) {
        val form = mutable.value.form ?: return
        if (form.saving || form.address == text) return
        change { copy(address = text, chainKey = null, problem = null) }
        checkFamily(form.id, text)
    }

    fun title(text: String) = edit { if (title == text) this else copy(title = text, problem = null) }

    fun notes(text: String) = edit { if (notes == text) this else copy(notes = text, problem = null) }

    /** Picks [hex] ("#RRGGBB"), or drops the colour when it is the one picked. */
    fun color(hex: String) = edit { copy(color = if (color == hex) "" else hex, problem = null) }

    /** Picks the icon [id], or drops the icon when it is the one picked. */
    fun icon(id: String) = edit { copy(icon = if (icon == id) "" else id, problem = null) }

    /** Adds [walletId] to a new entry's wallets, or takes it out. */
    fun toggleWallet(walletId: String) = edit {
        if (editing != null) this
        else copy(wallets = if (walletId in wallets) wallets - walletId else wallets + walletId, problem = null)
    }

    /** Writes the entry: a new one to each chosen wallet, a changed one in place. The page closes once it is stored. */
    fun save() {
        val now = mutable.value
        val form = now.form ?: return
        if (!form.canSave) return
        change { copy(saving = true, problem = null) }
        scope.launch {
            val problem = guarded { store(form, now) }
            finish(form.id, problem)
        }
    }

    fun askDelete() = edit { if (editing == null) this else copy(deleteAsked = true) }

    fun cancelDelete() = change { copy(deleteAsked = false) }

    /** Removes the entry being edited from the shown wallet's book. */
    fun delete() {
        val now = mutable.value
        val form = now.form ?: return
        val editing = form.editing ?: return
        val walletId = now.walletId ?: return
        if (form.saving || !form.deleteAsked) return
        change { copy(saving = true, deleteAsked = false, problem = null) }
        scope.launch {
            val problem = guarded {
                // An entry already gone is what the delete asked for.
                when (val wrote = seams.store(walletId).remove(editing)) {
                    is ContactWrite.Refused -> if (wrote.refusal == ContactRefusal.NotFound) null else NOT_SAVED
                    else -> problemOf(wrote, now.wallet?.name.orEmpty())
                }
            }
            finish(form.id, problem)
        }
    }

    /** Back: the delete question, then the entry page, then the screen; nothing leaves while a write is under way. */
    fun back() {
        val form = mutable.value.form
        when {
            form == null -> seams.back()
            form.saving -> Unit
            form.deleteAsked -> cancelDelete()
            else -> mutable.update { it.copy(form = null) }
        }
    }

    /** Leaves for the Scan tab, where a contact's code is read. */
    fun scan() = seams.scan()

    private fun openScanned(scanned: ScannedContact) {
        val walletId = mutable.value.walletId ?: return
        val form = ContactForm(
            id = ++forms,
            editing = null,
            address = scanned.address,
            title = scanned.title,
            notes = scanned.notes,
            color = scanned.color,
            icon = scanned.icon,
            wallets = setOf(walletId),
            scanned = true,
        )
        mutable.update { it.copy(form = form) }
        checkFamily(form.id, form.address)
    }

    // Reads the shown wallet's book; a later read's answer wins over an earlier one still on its way.
    private fun read() {
        val turn = ++reads
        val walletId = mutable.value.walletId
        if (walletId == null) {
            mutable.update { it.copy(contacts = emptyList(), reading = false, unreadable = false) }
            return
        }
        mutable.update { it.copy(reading = true) }
        scope.launch {
            val read = try {
                withContext(io) { seams.store(walletId).contacts() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (turn != reads) return@launch
            val sorted = read.orEmpty().sortedWith(BY_TITLE)
            mutable.update { it.copy(contacts = sorted, reading = false, unreadable = read == null) }
        }
    }

    // The family of the form's address, asked off the main thread; only the latest question's answer is kept.
    private fun checkFamily(formId: Int, address: String) {
        familyCheck?.cancel()
        familyCheck = scope.launch {
            val chainKey = withContext(io) { seams.families.chainKeyOf(address) }
            mutable.update { s ->
                val form = s.form
                val asked = form != null && form.id == formId && form.address == address
                if (asked) s.copy(form = form?.copy(chainKey = chainKey)) else s
            }
        }
    }

    private suspend fun store(form: ContactForm, now: ContactsState): UiMessage? {
        val address = form.address.trim()
        if (seams.families.chainKeyOf(address) == null) return UiMessage.of(R.string.contacts_problem_address)
        val contact = Contact(address, form.title, form.notes, form.color, form.icon)
        if (form.editing != null) {
            val wallet = now.wallet ?: return NOT_SAVED
            return problemOf(seams.store(wallet.id).update(form.editing, contact), wallet.name)
        }
        val targets = now.wallets.filter { it.id in form.wallets }
        if (targets.isEmpty()) return NOT_SAVED
        // Every wallet is asked first, so one that would refuse stops the entry before any wallet holds it.
        for (wallet in targets) {
            val book = seams.store(wallet.id)
            if (book.find(address) != null) return UiMessage.of(R.string.contacts_problem_duplicate, wallet.name)
            if (book.contacts().size >= seams.limits.perWallet) {
                return UiMessage.of(R.string.contacts_problem_full, wallet.name)
            }
        }
        for (wallet in targets) {
            problemOf(seams.store(wallet.id).add(contact), wallet.name)?.let { return it }
        }
        return null
    }

    // Runs a write on [io]; a store that throws (a locked device) reads as "not saved", a cancellation stays one.
    private suspend fun guarded(write: suspend () -> UiMessage?): UiMessage? = try {
        withContext(io) { write() }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        NOT_SAVED
    }

    // The write for form [formId] ended: stored, the page closes and the list is read again; refused, it says why.
    private fun finish(formId: Int, problem: UiMessage?) {
        mutable.update { s ->
            val form = s.form
            when {
                form == null || form.id != formId -> s
                problem == null -> s.copy(form = null)
                else -> s.copy(form = form.copy(saving = false, problem = problem))
            }
        }
        read()
    }

    // A change the person makes: none while a write is under way.
    private fun edit(next: ContactForm.() -> ContactForm) {
        if (mutable.value.form?.saving == true) return
        change(next)
    }

    private fun change(next: ContactForm.() -> ContactForm) =
        mutable.update { s -> s.form?.let { s.copy(form = it.next()) } ?: s }

    private companion object {
        val NOT_SAVED: UiMessage = UiMessage.of(R.string.contacts_problem_not_saved)

        val BY_TITLE: Comparator<Contact> =
            compareBy(String.CASE_INSENSITIVE_ORDER, Contact::title).thenBy(Contact::address)

        fun problemOf(wrote: ContactWrite, walletName: String): UiMessage? = when (wrote) {
            ContactWrite.Saved -> null
            ContactWrite.NotSaved -> NOT_SAVED
            is ContactWrite.Refused -> when (wrote.refusal) {
                ContactRefusal.BadAddress -> UiMessage.of(R.string.contacts_problem_address)
                ContactRefusal.EmptyTitle -> UiMessage.of(R.string.contacts_problem_title_empty)
                ContactRefusal.TitleTooLong -> UiMessage.of(R.string.contacts_problem_title_long)
                ContactRefusal.NotesTooLong -> UiMessage.of(R.string.contacts_problem_notes_long)
                ContactRefusal.BadTitle, ContactRefusal.BadNotes -> UiMessage.of(R.string.contacts_problem_text)
                ContactRefusal.Duplicate -> UiMessage.of(R.string.contacts_problem_duplicate, walletName)
                ContactRefusal.BookFull -> UiMessage.of(R.string.contacts_problem_full, walletName)
                ContactRefusal.NotFound -> UiMessage.of(R.string.contacts_problem_gone)
                ContactRefusal.None, ContactRefusal.BadWalletId, ContactRefusal.BadColor, ContactRefusal.BadIcon,
                -> NOT_SAVED
            }
        }
    }
}

// The state under a new wallet list: the shown wallet kept while it exists, else [preferred], else the first; a form
// whose wallet has gone closes, and a new entry loses the wallets that have.
private fun ContactsState.withWallets(wallets: List<ContactWallet>, preferred: String?): ContactsState {
    fun held(id: String?): String? = id?.takeIf { wanted -> wallets.any { it.id == wanted } }
    val shown = held(walletId) ?: held(preferred) ?: wallets.firstOrNull()?.id
    val kept = form?.takeIf { shown == walletId }
        ?.let { f -> f.copy(wallets = f.wallets.filterTo(LinkedHashSet()) { id -> wallets.any { it.id == id } }) }
    val entries = if (shown == walletId) contacts else emptyList()
    return copy(wallets = wallets, walletId = shown, form = kept, contacts = entries)
}
