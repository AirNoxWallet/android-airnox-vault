package app.airnox.vault.ui.journal

import app.airnox.vault.crypto.SapFingerprint
import app.airnox.vault.journal.ActionRecords
import app.airnox.vault.journal.JournalEntry
import app.airnox.vault.journal.JournalField
import app.airnox.vault.journal.JournalItem
import app.airnox.vault.journal.JournalKind
import app.airnox.vault.journal.JournalOutcome
import app.airnox.vault.journal.JournalRecord
import app.airnox.vault.journal.SegmentedJournalStore
import app.airnox.vault.journal.SegmentedJournalStoreTest
import app.airnox.vault.transport.NativePeerStore
import app.airnox.vault.transport.SapPairingSession
import java.io.File
import java.time.ZoneOffset
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The journal screen's presenter over a real segment store: newest first by sequence whatever the clock says, the
 * filters, an approval folded into its result, paging, and each empty state. */
class JournalControllerTest {

    private val dir = File.createTempFile("journal-screen", "").apply { delete(); mkdirs() }
    private val store = SegmentedJournalStore(dir, SegmentedJournalStoreTest.FakeCipher())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    private class StoreSeams(private val store: SegmentedJournalStore) : JournalSeams {
        var wallets = listOf(JournalWallet(MAIN, "Main"))
        var peers = emptyMap<String, String>()
        var peersFault: Exception? = null
        var keyMissing = 0
        var failed = false
        var reads = 0
        override var noDeletedWalletAt: DeletedWalletProbe? = null
        var backs = 0

        override suspend fun page(before: Long?, limit: Int, filter: (JournalEntry) -> Boolean): JournalRead {
            reads++
            if (failed) return JournalRead.Failed
            if (keyMissing > 0) {
                keyMissing--
                return JournalRead.KeyNotHeld
            }
            return JournalRead.Page(store.page(before, limit, filter))
        }

        override fun wallets() = wallets

        override suspend fun peerNames(): Map<String, String> = peersFault?.let { throw it } ?: peers

        override fun back() {
            backs++
        }
    }

    private val seams = StoreSeams(store)
    private val pauses = mutableListOf<Long>()

    private fun controller() = JournalController(seams, scope, { ZoneOffset.UTC }, { DAY * 10 + 1 }, { pauses += it })

    @After
    fun tearDown() {
        scope.cancel()
        dir.deleteRecursively()
    }

    private fun append(
        kind: JournalKind,
        outcome: JournalOutcome,
        atMs: Long = DAY * 10,
        texts: Map<JournalField, String> = mapOf(JournalField.WALLET_ID to MAIN, JournalField.WALLET_NAME to "Main"),
        numbers: Map<JournalField, Long> = emptyMap(),
        items: List<JournalItem> = emptyList(),
    ): JournalEntry = store.append(JournalRecord.of(atMs, kind, outcome, texts, numbers, items), 8192)

    private val JournalState.seqs: List<Long> get() = lines.map { it.entry.seq }

    @Test
    fun newestFirstBySeqEvenWhenALaterEntryHasAnEarlierClock() {
        val a = append(JournalKind.WALLET_ADD, JournalOutcome.CREATED, atMs = DAY * 10)
        val b = append(JournalKind.WALLET_ADD, JournalOutcome.CREATED, atMs = DAY * 3)
        val c = append(JournalKind.WALLET_ADD, JournalOutcome.CREATED, atMs = DAY * 7)
        val state = controller().current
        assertEquals(listOf(c.seq, b.seq, a.seq), state.seqs)
        assertEquals(listOf(7L, 3L, 10L), state.lines.map { it.epochDay })
        assertEquals(10L, state.today)
    }

    @Test
    fun importantKeepsExactlyTheImportantOutcomes() {
        val important = mutableListOf<Long>()
        JournalKind.entries.forEach { kind ->
            kind.outcomes.forEach { outcome ->
                val e = append(kind, outcome)
                if (outcome in kind.important) important += e.seq
            }
        }
        val c = controller()
        while (!c.current.complete) c.nearEnd()
        assertEquals(important.reversed(), c.current.seqs)
        c.showImportant(false)
        while (!c.current.complete) c.nearEnd()
        assertEquals(JournalKind.entries.sumOf { it.outcomes.size }, c.current.lines.size)
    }

    @Test
    fun theKindFilterKeepsItsGroupOnly() {
        JournalKind.entries.forEach { kind -> kind.outcomes.forEach { append(kind, it) } }
        val c = controller()
        c.showImportant(false)
        JournalKindFilter.entries.filter { it != JournalKindFilter.ALL }.forEach { group ->
            c.chooseKind(group)
            while (!c.current.complete) c.nearEnd()
            assertTrue(group.name, c.current.lines.isNotEmpty())
            assertTrue(group.name, c.current.lines.all { kindGroupOf(it.entry.record) == group })
        }
        assertEquals(JournalKindFilter.SIGNATURES, kindGroupOf(JournalRecord.of(0L, JournalKind.TX_SIGN, JournalOutcome.SIGNED)))
        for (mark in listOf(JournalOutcome.MARKED_COLD, JournalOutcome.MARKED_HOT)) {
            assertEquals(JournalKindFilter.WALLETS, kindGroupOf(JournalRecord.of(0L, JournalKind.WALLET_MARK, mark)))
        }
        assertEquals(JournalKindFilter.REQUESTS, kindGroupOf(JournalRecord.of(0L, JournalKind.TX_SIGN, JournalOutcome.DECLINED)))
    }

    @Test
    fun theWalletFilterKeepsEntriesThatNameTheWalletOnTheEntryOrInAnItem() {
        seams.wallets = listOf(JournalWallet(MAIN, "Main"), JournalWallet(SPARE, "Spare"))
        val main = append(JournalKind.WALLET_ADD, JournalOutcome.CREATED)
        append(JournalKind.WALLET_ADD, JournalOutcome.CREATED, texts = mapOf(JournalField.WALLET_ID to SPARE))
        val unpair = append(
            JournalKind.UNPAIR, JournalOutcome.FORGOTTEN, texts = mapOf(JournalField.PEER_NAME to "Office"),
            items = listOf(JournalItem(mapOf(JournalField.WALLET_ID to MAIN))),
        )
        val c = controller()
        c.chooseWallet(JournalWalletFilter.One(MAIN))
        assertEquals(listOf(unpair.seq, main.seq), c.current.seqs)
    }

    @Test
    fun aDeletedWalletsPeriodOfUseIsGreyAndARerunWalletsNewEntriesAreNot() {
        val old = append(JournalKind.TX_SIGN, JournalOutcome.DECLINED)
        val deleted = append(JournalKind.WALLET_DELETE, JournalOutcome.DELETED)
        val added = append(JournalKind.WALLET_ADD, JournalOutcome.IMPORTED)
        val fresh = append(JournalKind.TX_SIGN, JournalOutcome.DECLINED)
        val c = controller()
        assertEquals(
            listOf(fresh.seq to false, added.seq to false, deleted.seq to true, old.seq to true),
            c.current.lines.map { it.entry.seq to it.greyed },
        )
        c.chooseWallet(JournalWalletFilter.Deleted)
        assertEquals(listOf(deleted.seq, old.seq), c.current.seqs)
    }

    @Test
    fun aDeleteTheKindFilterLeavesOutStillGreysTheEntriesBeforeIt() {
        val old = append(JournalKind.TX_SIGN, JournalOutcome.DECLINED)
        append(JournalKind.WALLET_DELETE, JournalOutcome.DELETED)
        val c = controller()
        c.chooseKind(JournalKindFilter.REQUESTS)
        assertEquals(listOf(old.seq to true), c.current.lines.map { it.entry.seq to it.greyed })
    }

    @Test
    fun anApprovalIsFoldedIntoItsResultAndTheBroadcastIsTiedToIt() {
        val approval = append(JournalKind.TX_SIGN, JournalOutcome.APPROVED)
        val result = append(JournalKind.TX_SIGN, JournalOutcome.SIGNED, numbers = mapOf(JournalField.REF_SEQ to approval.seq))
        val broadcast = append(
            JournalKind.TX_BROADCAST, JournalOutcome.REPORTED, texts = mapOf(JournalField.TX_HASH to "0xabc"),
            numbers = mapOf(JournalField.REF_SEQ to approval.seq),
        )
        val lonely = append(JournalKind.TX_SIGN, JournalOutcome.APPROVED)
        val c = controller()
        assertEquals("the broadcast is not important", listOf(lonely.seq, result.seq), c.current.seqs)
        assertEquals(broadcast.seq, c.current.lines[1].broadcast?.seq)
        assertNull(c.current.lines[0].broadcast)
        c.showImportant(false)
        assertEquals(listOf(lonely.seq, broadcast.seq, result.seq), c.current.seqs)
    }

    @Test
    fun aResultThatIsNotImportantStillStandsForItsApprovalUnderImportant() {
        val approval = append(JournalKind.TX_SIGN, JournalOutcome.APPROVED)
        val late = append(JournalKind.TX_SIGN, JournalOutcome.LATE, numbers = mapOf(JournalField.REF_SEQ to approval.seq))
        assertFalse(late.record.important)
        assertEquals(listOf(late.seq), controller().current.seqs)
    }

    @Test
    fun pagesAreReadAsTheListNearsItsEnd() {
        repeat(120) { append(JournalKind.WALLET_ADD, JournalOutcome.CREATED) }
        val c = controller()
        assertEquals(JournalController.PAGE_SIZE, c.current.lines.size)
        assertFalse(c.current.complete)
        c.nearEnd()
        assertEquals(100, c.current.lines.size)
        c.nearEnd()
        assertEquals(120, c.current.lines.size)
        assertTrue(c.current.complete)
        val reads = seams.reads
        c.nearEnd()
        assertEquals("a complete list reads no more", reads, seams.reads)
        assertEquals((119L downTo 0L).toList(), c.current.seqs)
    }

    @Test
    fun aKeyStillOpeningIsWaitedForThenTheListShows() {
        append(JournalKind.WALLET_ADD, JournalOutcome.CREATED)
        seams.keyMissing = 2
        val c = controller()
        assertEquals(listOf(JournalController.KEY_WAIT_MS, JournalController.KEY_WAIT_MS), pauses)
        assertEquals(1, c.current.lines.size)
        assertNull(c.current.blank)
    }

    @Test
    fun aKeyThatStaysClosedSaysTheJournalCannotBeOpened() {
        append(JournalKind.WALLET_ADD, JournalOutcome.CREATED)
        seams.keyMissing = Int.MAX_VALUE
        val c = controller()
        assertEquals(JournalController.KEY_WAITS, pauses.size)
        assertEquals(JournalBlank.LOCKED, c.current.blank)
        assertFalse(c.current.reading)
    }

    @Test
    fun eachEmptyStateSaysWhyAndOffersItsWayOut() {
        val c = controller()
        assertEquals(JournalBlank.NOTHING_YET, c.current.blank)
        append(JournalKind.WALLET_RENAME, JournalOutcome.RENAMED)
        val d = controller()
        assertEquals(JournalBlank.NOTHING_IMPORTANT, d.current.blank)
        d.showAll()
        assertNull(d.current.blank)
        assertEquals(1, d.current.lines.size)
        d.chooseKind(JournalKindFilter.SECURITY)
        assertEquals(JournalBlank.NOTHING_MATCHES, d.current.blank)
        d.clearFilters()
        assertEquals(JournalKindFilter.ALL, d.current.kind)
        assertNull(d.current.blank)
        seams.failed = true
        assertEquals(JournalBlank.UNREADABLE, controller().current.blank)
    }

    @Test
    fun backLeavesAnEntryForTheListThenTheListForTheWorkspace() {
        val e = append(JournalKind.WALLET_ADD, JournalOutcome.CREATED)
        val c = controller()
        c.open(e.seq)
        assertNotNull(c.current.open)
        c.back()
        assertNull(c.current.open)
        assertEquals(0, seams.backs)
        c.back()
        assertEquals(1, seams.backs)
        c.open(999L)
        assertNull("a seq the list does not hold opens nothing", c.current.open)
    }

    @Test
    fun aDesktopGoesByTheRostersNameElseByTheNewestTheJournalHolds() {
        fun peer(id: String, name: String) = mapOf(JournalField.PEER_ID to id, JournalField.PEER_NAME to name)
        val paired = append(JournalKind.PAIR, JournalOutcome.PAIRED, texts = peer(OFFICE, "AirNox Wallet"))
        val shared = append(JournalKind.WALLET_SHARE, JournalOutcome.SHARED, texts = peer(OFFICE, "office-pc"))
        val other = append(JournalKind.PAIR, JournalOutcome.PAIRED, texts = peer(LAPTOP, "AirNox Wallet"))
        val unnamed = append(JournalKind.WALLET_ADD, JournalOutcome.CREATED)
        fun names(): Map<Long, String?> {
            val c = controller()
            c.showImportant(false)
            while (!c.current.complete) c.nearEnd()
            return c.current.lines.associate { it.entry.seq to it.peerName }
        }
        assertEquals(
            "the newest name the journal holds, per desktop",
            mapOf(other.seq to "AirNox Wallet", shared.seq to "office-pc", paired.seq to "office-pc", unnamed.seq to null),
            names(),
        )
        seams.peers = mapOf(OFFICE to "Office desk", LAPTOP to " ")
        assertEquals(
            "the roster's name while it is paired; a blank one is no name",
            mapOf(other.seq to "AirNox Wallet", shared.seq to "Office desk", paired.seq to "Office desk", unnamed.seq to null),
            names(),
        )
    }

    @Test
    fun theRosterIsKeyedByTheIdTheJournalKeepsForTheSameDesktop() {
        val office = ByteArray(32) { 0x0f }
        val laptop = ByteArray(32) { 0x1a }
        fun paired(static: ByteArray) = store.append(
            ActionRecords.paired(DAY * 10, SapFingerprint.of(static), "AirNox Wallet", SapPairingSession.Transport.BLE.code),
            8192,
        )
        fun rosterPeer(static: ByteArray, name: String) = NativePeerStore.Peer(
            staticPub = static,
            name = name,
            boundWallets = emptySet(),
            proAllowed = false,
            lastSeen = 1_700_000_000L,
            transport = SapPairingSession.Transport.BLE,
            counter = null,
        )
        val first = paired(office)
        val second = paired(laptop)
        val roster = rosterNames(listOf(rosterPeer(office, "Office desk"), rosterPeer(laptop, "Laptop")))
        assertEquals(
            "each paired desktop under the id its pairing entry keeps",
            mapOf(
                first.record.texts.getValue(JournalField.PEER_ID) to "Office desk",
                second.record.texts.getValue(JournalField.PEER_ID) to "Laptop",
            ),
            roster,
        )
        seams.peers = roster
        val c = controller()
        c.showImportant(false)
        while (!c.current.complete) c.nearEnd()
        assertEquals(
            mapOf(first.seq to "Office desk", second.seq to "Laptop"),
            c.current.lines.associate { it.entry.seq to it.peerName },
        )
    }

    @Test
    fun aBlankNameInTheJournalIsNoNameLikeABlankRosterName() {
        fun peer(id: String, name: String) = mapOf(JournalField.PEER_ID to id, JournalField.PEER_NAME to name)
        val named = append(JournalKind.PAIR, JournalOutcome.PAIRED, texts = peer(OFFICE, "office-pc"))
        val blank = append(JournalKind.WALLET_SHARE, JournalOutcome.SHARED, texts = peer(OFFICE, "  "))
        val onlyBlank = append(JournalKind.PAIR, JournalOutcome.PAIRED, texts = peer(LAPTOP, " "))
        val c = controller()
        c.showImportant(false)
        while (!c.current.complete) c.nearEnd()
        assertEquals(
            "a newer blank name neither hides the older name nor stands for the desktop",
            mapOf(onlyBlank.seq to null, blank.seq to "office-pc", named.seq to "office-pc"),
            c.current.lines.associate { it.entry.seq to it.peerName },
        )
    }

    @Test
    fun aCancelledRosterReadReadsNoPageAndAFailedOneReadsWithNoRoster() {
        val peer = mapOf(JournalField.PEER_ID to OFFICE, JournalField.PEER_NAME to "office-pc")
        append(JournalKind.WALLET_SHARE, JournalOutcome.SHARED, texts = peer)
        seams.peersFault = CancellationException("the reading was replaced")
        controller()
        assertEquals("a cancelled reading reads no page", 0, seams.reads)
        seams.peersFault = IllegalStateException("the roster is locked")
        val c = controller()
        c.showImportant(false)
        assertTrue(seams.reads > 0)
        assertEquals(listOf<String?>("office-pc"), c.current.lines.map { it.peerName })
    }

    @Test
    fun aFilterChangeStartsTheListAgainUnderANewGeneration() {
        append(JournalKind.WALLET_ADD, JournalOutcome.CREATED)
        val c = controller()
        val first = c.current.listGeneration
        c.showImportant(false)
        assertEquals(first + 1, c.current.listGeneration)
        c.showImportant(false)
        assertEquals("the same choice reads nothing again", first + 1, c.current.listGeneration)
    }

    @Test
    fun noDeletedWalletMeansNoDeletedWalletsChoice() {
        repeat(3) { append(JournalKind.WALLET_ADD, JournalOutcome.CREATED) }
        val c = controller()
        assertTrue(c.current.complete)
        assertFalse(c.current.deletedWallets)
        assertEquals("the reading saw it all: no probe", 1, seams.reads)
    }

    @Test
    fun aDeletedWalletOnTheFirstPageOffersTheChoiceWithoutAProbe() {
        append(JournalKind.WALLET_ADD, JournalOutcome.CREATED, texts = mapOf(JournalField.WALLET_ID to "gone"))
        repeat(JournalController.PAGE_SIZE + 5) { append(JournalKind.WALLET_ADD, JournalOutcome.CREATED) }
        append(JournalKind.WALLET_DELETE, JournalOutcome.DELETED, texts = mapOf(JournalField.WALLET_ID to "old"))
        val c = controller()
        assertTrue(c.current.deletedWallets)
        assertEquals(1, seams.reads)
    }

    @Test
    fun aDeletedWalletPastTheFirstPageIsFoundByTheProbe() {
        append(JournalKind.WALLET_ADD, JournalOutcome.CREATED, texts = mapOf(JournalField.WALLET_ID to "gone"))
        repeat(JournalController.PAGE_SIZE + 5) { append(JournalKind.WALLET_ADD, JournalOutcome.CREATED) }
        val c = controller()
        assertFalse("not yet read by the list", c.current.lines.any { it.greyed })
        assertTrue(c.current.deletedWallets)
        assertEquals("one page, the newest entry, one probe", 3, seams.reads)
        c.chooseKind(JournalKindFilter.SIGNATURES)
        assertTrue("it stays across filters", c.current.deletedWallets)
        assertEquals("probed once", 4, seams.reads)
        assertEquals("a find is not kept as a none", null, seams.noDeletedWalletAt)
    }

    @Test
    fun theProbeFindsNothingInAJournalWithoutOneAndIsNotRepeatedUntilItMoves() {
        repeat(JournalController.PAGE_SIZE + 5) { append(JournalKind.WALLET_ADD, JournalOutcome.CREATED) }
        assertFalse(controller().current.deletedWallets)
        assertEquals(3, seams.reads)
        assertFalse(controller().current.deletedWallets)
        assertEquals("the screen again: its page and the newest entry, no probe", 5, seams.reads)
        append(JournalKind.WALLET_ADD, JournalOutcome.CREATED, texts = mapOf(JournalField.WALLET_ID to "gone"))
        repeat(JournalController.PAGE_SIZE + 5) { append(JournalKind.WALLET_ADD, JournalOutcome.CREATED) }
        assertTrue("newer entries are probed again", controller().current.deletedWallets)
    }

    @Test
    fun aDeletedWalletIsWhatTheMarksDrawGrey() {
        fun r(kind: JournalKind, id: String?) = JournalRecord.of(
            0L, kind, kind.outcomes.first(), texts = id?.let { mapOf(JournalField.WALLET_ID to it) } ?: emptyMap(),
        )
        val live = setOf(MAIN)
        assertFalse(namesDeletedWallet(r(JournalKind.WALLET_ADD, MAIN), live))
        assertTrue(namesDeletedWallet(r(JournalKind.WALLET_ADD, "gone"), live))
        assertTrue("a deletion of a wallet added again", namesDeletedWallet(r(JournalKind.WALLET_DELETE, MAIN), live))
        assertFalse("no wallet named", namesDeletedWallet(r(JournalKind.WALLET_DELETE, null), live))
    }

    private companion object {
        const val MAIN = "wi:main"
        const val SPARE = "wi:spare"
        const val OFFICE = "0f0f0f0f0f0f0f0f0f0f0f0f0f0f0f0f"
        const val LAPTOP = "1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a"
        const val DAY = 86_400_000L
    }
}
