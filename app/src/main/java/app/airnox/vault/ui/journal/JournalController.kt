package app.airnox.vault.ui.journal

import app.airnox.vault.crypto.SapFingerprint
import app.airnox.vault.journal.DeletedWalletMarks
import app.airnox.vault.journal.JournalEntry
import app.airnox.vault.journal.JournalField
import app.airnox.vault.journal.JournalKind
import app.airnox.vault.journal.JournalOutcome
import app.airnox.vault.journal.JournalPage
import app.airnox.vault.journal.JournalRecord
import app.airnox.vault.transport.NativePeerStore
import java.time.Instant
import java.time.ZoneId
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the journal screen reads, and its way out. [page] reads up to `limit` entries older than `before`;
 * [peerNames] are the desktops paired now, empty when the roster cannot be read. */
interface JournalSeams {
    suspend fun page(before: Long?, limit: Int, filter: (JournalEntry) -> Boolean): JournalRead

    fun wallets(): List<JournalWallet>

    suspend fun peerNames(): Map<String, String>

    fun back()

    /** Where a probe last found that no entry names a deleted wallet, kept for the journal's life so that one is
     * not read whole at every opening of the screen; null when never. */
    var noDeletedWalletAt: DeletedWalletProbe?
        get() = null
        set(value) {}
}

/** A probe's mark: the journal's [newest] entry and the [live] wallets it was taken with; either moving voids it. */
data class DeletedWalletProbe(val newest: Long?, val live: Set<String>)

/** The roster as [JournalSeams.peerNames] gives it: each paired desktop's name, keyed by its fingerprint
 * ([SapFingerprint.of] its static key), the id every journal entry that names a desktop keeps. */
fun rosterNames(peers: List<NativePeerStore.Peer>): Map<String, String> =
    peers.associate { SapFingerprint.of(it.staticPub) to it.name }

/** A wallet the Wallet filter offers. */
data class JournalWallet(val id: String, val name: String)

/** What a [JournalSeams.page] read gave. */
sealed interface JournalRead {
    data class Page(val page: JournalPage) : JournalRead

    /** The journal key is not held: the app is locked, or the key is still opening after an unlock. */
    data object KeyNotHeld : JournalRead

    /** There is no journal, or reading it failed. */
    data object Failed : JournalRead
}

/** The Wallet filter: every entry, one wallet's, or those of a deleted wallet's period of use. */
sealed interface JournalWalletFilter {
    data object All : JournalWalletFilter

    data class One(val id: String) : JournalWalletFilter

    data object Deleted : JournalWalletFilter
}

/** The Kind filter's groups; [kindGroupOf] places every record in exactly one. */
enum class JournalKindFilter { ALL, SIGNATURES, REQUESTS, ADDRESSES, DEVICES, WALLETS, SECURITY }

/** One row of the list: [entry] drawn grey and marked when [greyed] (a deleted wallet's period of use), on the day
 * [epochDay] (local time), with the desktop's [broadcast] report of its signature when one was read. */
data class JournalLine(
    val entry: JournalEntry,
    val greyed: Boolean,
    val epochDay: Long,
    val broadcast: JournalEntry?,
    val peerName: String? = null,
)

/** Why the list is empty, when it is and the reading has finished. */
enum class JournalBlank { NOTHING_YET, NOTHING_IMPORTANT, NOTHING_MATCHES, UNREADABLE, LOCKED }

/** The screen's state. */
data class JournalState(
    val important: Boolean = true,
    val wallet: JournalWalletFilter = JournalWalletFilter.All,
    val kind: JournalKindFilter = JournalKindFilter.ALL,
    val wallets: List<JournalWallet> = emptyList(),
    val lines: List<JournalLine> = emptyList(),
    val listGeneration: Int = 0,
    val reading: Boolean = false,
    val complete: Boolean = false,
    val someUnreadable: Boolean = false,
    val blank: JournalBlank? = null,
    val today: Long = 0L,
    val open: JournalLine? = null,
    val deletedWallets: Boolean = false,
)

/** The journal screen's presenter: reads the journal a page at a time, newest first by seq, through the filters
 * ("Important" by default, a wallet, a kind), with a deleted wallet's rows marked, an approval folded into the
 * result that names it, and the desktop's broadcast report tied to its signature. */
class JournalController(
    private val seams: JournalSeams,
    private val scope: CoroutineScope,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val clock: () -> Long = System::currentTimeMillis,
    private val pause: suspend (Long) -> Unit = { delay(it) },
) {
    private val mutable = MutableStateFlow(JournalState())
    private var reading: Reading? = null
    private var job: Job? = null
    private var probed = false

    val state: StateFlow<JournalState> = mutable.asStateFlow()

    /** The state now, for tests. */
    val current: JournalState get() = state.value

    init {
        restart(JournalState())
    }

    /** The "Important" / "All" choice. */
    fun showImportant(important: Boolean) {
        if (important != current.important) restart(current.copy(important = important))
    }

    fun chooseWallet(filter: JournalWalletFilter) {
        if (filter != current.wallet) restart(current.copy(wallet = filter))
    }

    fun chooseKind(filter: JournalKindFilter) {
        if (filter != current.kind) restart(current.copy(kind = filter))
    }

    /** The empty state's "Clear filters": every wallet and every kind. */
    fun clearFilters() = restart(current.copy(wallet = JournalWalletFilter.All, kind = JournalKindFilter.ALL))

    /** The empty state's "Show all". */
    fun showAll() = showImportant(false)

    /** The list neared its end: the next page, unless one is being read or there is none. */
    fun nearEnd() = load()

    /** Show the entry at [seq] on its own page; a seq the list does not hold is ignored. */
    fun open(seq: Long) {
        val line = current.lines.firstOrNull { it.entry.seq == seq } ?: return
        mutable.update { it.copy(open = line) }
    }

    /** Back: from an entry to the list, from the list out of the screen. */
    fun back() {
        if (current.open != null) mutable.update { it.copy(open = null) } else seams.back()
    }

    private fun restart(base: JournalState) {
        job?.cancel()
        val wallets = runCatching { seams.wallets() }.getOrDefault(emptyList())
        val wallet = base.wallet.takeUnless { it is JournalWalletFilter.One && wallets.none { w -> w.id == it.id } }
            ?: JournalWalletFilter.All
        val next = base.copy(
            wallet = wallet,
            wallets = wallets,
            lines = emptyList(),
            listGeneration = base.listGeneration + 1,
            reading = false,
            complete = false,
            someUnreadable = false,
            blank = null,
            open = null,
            today = epochDayOf(clock()),
        )
        reading = Reading(next.important, next.wallet, next.kind, wallets.map { it.id }.toSet())
        mutable.value = next
        load()
    }

    private fun load() {
        val r = reading ?: return
        if (r.complete || job?.isActive == true) return
        mutable.update { it.copy(reading = true) }
        job = scope.launch {
            if (r.roster == null) {
                r.roster = try {
                    seams.peerNames()
                } catch (e: CancellationException) {
                    throw e // a cancelled reading reads no page
                } catch (e: Exception) {
                    emptyMap()
                }
            }
            var waits = 0
            while (true) {
                when (val read = seams.page(r.before, PAGE_SIZE, r::accept)) {
                    is JournalRead.Page -> {
                        if (reading === r) took(r, read.page)
                        return@launch
                    }
                    JournalRead.KeyNotHeld -> {
                        if (waits++ >= KEY_WAITS) return@launch ended(r, JournalBlank.LOCKED)
                        pause(KEY_WAIT_MS)
                    }
                    JournalRead.Failed -> return@launch ended(r, JournalBlank.UNREADABLE)
                }
            }
        }
    }

    private fun took(r: Reading, page: JournalPage) {
        r.before = page.before
        r.complete = page.before == null
        r.unreadable += page.unreadable
        if (r.sawDeleted) mutable.update { it.copy(deletedWallets = true) }
        if (!probed) {
            probed = true
            if (!r.sawDeleted && !r.complete) probe(r.live)
        }
        val added = page.entries.map { e ->
            val ref = e.record.numbers[JournalField.REF_SEQ]
            val broadcast = ref?.let { r.broadcasts[it] }
            JournalLine(e, r.greyed[e.seq] == true, epochDayOf(e.record.atMs), broadcast, r.peerNameOf(e.record))
        }
        mutable.update { s ->
            val lines = s.lines + added
            s.copy(
                lines = lines,
                reading = false,
                complete = r.complete,
                someUnreadable = r.unreadable > 0,
                blank = if (lines.isEmpty() && r.complete) blankOf(s, r) else null,
            )
        }
    }

    // One read for the newest entry of a deleted wallet: the Wallet filter offers them once one is found. Skipped
    // when an earlier probe found none and the newest entry and the wallets are the same.
    private fun probe(live: Set<String>) = scope.launch {
        val newest = pageOrNull { seams.page(null, 1) { true } } ?: return@launch
        val mark = DeletedWalletProbe(newest.entries.firstOrNull()?.seq, live)
        if (seams.noDeletedWalletAt == mark) return@launch
        val found = pageOrNull { seams.page(null, 1) { namesDeletedWallet(it.record, live) } } ?: return@launch
        if (found.entries.isNotEmpty()) mutable.update { it.copy(deletedWallets = true) } else seams.noDeletedWalletAt = mark
    }

    // [read]'s page, waiting a few times while the key is not held; null when it cannot be had.
    private suspend fun pageOrNull(read: suspend () -> JournalRead): JournalPage? {
        var waits = 0
        while (true) {
            when (val r = read()) {
                is JournalRead.Page -> return r.page
                JournalRead.KeyNotHeld -> {
                    if (waits++ >= KEY_WAITS) return null
                    pause(KEY_WAIT_MS)
                }
                JournalRead.Failed -> return null
            }
        }
    }

    private fun ended(r: Reading, blank: JournalBlank) {
        if (reading !== r) return
        r.complete = true
        mutable.update { s -> s.copy(reading = false, complete = true, blank = if (s.lines.isEmpty()) blank else null) }
    }

    private fun blankOf(s: JournalState, r: Reading): JournalBlank = when {
        r.examined == 0 -> if (r.unreadable > 0) JournalBlank.UNREADABLE else JournalBlank.NOTHING_YET
        s.wallet != JournalWalletFilter.All || s.kind != JournalKindFilter.ALL -> JournalBlank.NOTHING_MATCHES
        else -> JournalBlank.NOTHING_IMPORTANT
    }

    private fun epochDayOf(ms: Long): Long = Instant.ofEpochMilli(ms).atZone(zone()).toLocalDate().toEpochDay()

    /** One reading of the list under one set of filters: it sees every entry the store reads, newest first, so the
     * deleted-wallet marks, the results that fold their approvals, the broadcast reports and the desktops' newest
     * names see entries the filters leave out too. */
    private class Reading(
        private val important: Boolean,
        private val wallet: JournalWalletFilter,
        private val kind: JournalKindFilter,
        val live: Set<String>,
    ) {
        private val marks = DeletedWalletMarks(live)
        private val folded = HashSet<Long>()
        val broadcasts = HashMap<Long, JournalEntry>()
        val greyed = HashMap<Long, Boolean>()
        private val named = HashMap<String, String>()
        var roster: Map<String, String>? = null
        var examined = 0
        var unreadable = 0
        var before: Long? = null
        var complete = false
        var sawDeleted = false

        fun accept(e: JournalEntry): Boolean {
            examined++
            val grey = marks.greyed(e)
            if (grey) sawDeleted = true
            val r = e.record
            val ref = r.numbers[JournalField.REF_SEQ]
            val peer = r.texts[JournalField.PEER_ID]
            val name = r.texts[JournalField.PEER_NAME]
            if (peer != null && !name.isNullOrBlank()) named.putIfAbsent(peer, name)
            if (r.kind == JournalKind.TX_BROADCAST && ref != null) broadcasts.putIfAbsent(ref, e)
            if (r.signing && ref != null) folded += ref
            if (r.signing && r.outcome == JournalOutcome.APPROVED && e.seq in folded) return false
            val kept = (!important || r.important || (r.signing && ref != null)) &&
                (kind == JournalKindFilter.ALL || kindGroupOf(r) == kind) &&
                when (wallet) {
                    JournalWalletFilter.All -> true
                    JournalWalletFilter.Deleted -> grey
                    is JournalWalletFilter.One -> r.names(wallet.id)
                }
            if (kept) greyed[e.seq] = grey
            return kept
        }

        // Newest first, so by the time an entry is listed every newer name for its desktop has been read.
        fun peerNameOf(record: JournalRecord): String? {
            val peer = record.texts[JournalField.PEER_ID] ?: return null
            return roster?.get(peer)?.takeIf { it.isNotBlank() } ?: named[peer]
        }
    }

    companion object {
        const val PAGE_SIZE = 50
        const val KEY_WAITS = 10
        const val KEY_WAIT_MS = 500L
    }
}

/** Whether [record] is one [DeletedWalletMarks] draws as a deleted wallet's with [live] the wallets on the phone:
 * it names a wallet that is gone, or is a wallet's deletion. */
internal fun namesDeletedWallet(record: JournalRecord, live: Set<String>): Boolean {
    val id = record.texts[JournalField.WALLET_ID] ?: return false
    return record.kind == JournalKind.WALLET_DELETE || id !in live
}

/** A signature's kind: its approval is folded into the result that names it by seq. */
internal val JournalRecord.signing: Boolean get() = kind == JournalKind.TX_SIGN || kind == JournalKind.MSG_SIGN

/** Whether this record is about the wallet [id], on the entry or in an item. */
internal fun JournalRecord.names(id: String): Boolean =
    texts[JournalField.WALLET_ID] == id || items.any { it.texts[JournalField.WALLET_ID] == id }

/** Where a signature ended with a key put to use; the rest of a signature's outcomes are a request's. */
private val SIGNATURE_OUTCOMES = setOf(
    JournalOutcome.APPROVED, JournalOutcome.SIGNED, JournalOutcome.SIGN_FAILED, JournalOutcome.LATE,
    JournalOutcome.DEVICE_FAULT,
)

/** The Kind filter's group [record] belongs to; never [JournalKindFilter.ALL]. */
fun kindGroupOf(record: JournalRecord): JournalKindFilter = when (record.kind) {
    JournalKind.TX_SIGN, JournalKind.MSG_SIGN ->
        if (record.outcome in SIGNATURE_OUTCOMES) JournalKindFilter.SIGNATURES else JournalKindFilter.REQUESTS
    JournalKind.TX_BROADCAST, JournalKind.AUTO_CONFIRM -> JournalKindFilter.SIGNATURES
    JournalKind.META_CONFIRM -> JournalKindFilter.REQUESTS
    JournalKind.ADDRESS_VERIFY -> JournalKindFilter.ADDRESSES
    JournalKind.PAIR, JournalKind.UNPAIR, JournalKind.WALLET_SHARE -> JournalKindFilter.DEVICES
    JournalKind.WALLET_ADD, JournalKind.WALLET_RENAME, JournalKind.WALLET_MARK, JournalKind.WALLET_DELETE ->
        JournalKindFilter.WALLETS
    JournalKind.UNLOCK_LOCKOUT, JournalKind.STORAGE_RESET, JournalKind.JOURNAL_GAP, JournalKind.PASSWORD_CHANGE,
    JournalKind.PHRASE_SHOWN,
    -> JournalKindFilter.SECURITY
}
