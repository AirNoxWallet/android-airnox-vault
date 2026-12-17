package app.airnox.vault.journal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The entries of the actions outside a signing session: each kind keeps its own fields and nothing else, a
 * grant's diff writes one entry per wallet it changed, and every record goes through the codec unchanged. */
class ActionRecordsTest {
    private val names = mapOf("wi:a" to "Main", "wi:b" to "Cold")

    private fun roundTrips(r: JournalRecord) {
        val e = JournalEntry(3, r)
        assertEquals(e, JournalCodec.decodeEntry(JournalCodec.encodeEntry(e)))
    }

    @Test
    fun aPairingNamesTheDesktopAndItsLink() {
        val r = ActionRecords.paired(10, "fp01", "Desk", 1)
        assertEquals(JournalKind.PAIR to JournalOutcome.PAIRED, r.kind to r.outcome)
        assertEquals(mapOf(JournalField.PEER_ID to "fp01", JournalField.PEER_NAME to "Desk"), r.texts)
        assertEquals(mapOf(JournalField.TRANSPORT to 1L), r.numbers)
        assertTrue(r.important)
        roundTrips(r)
    }

    @Test
    fun aRefusedPairingTellsThePersonFromThePhoneAndNamesNoDesktop() {
        val person = ActionRecords.pairingRefused(10, refusedByPhone = false, transport = 2)
        val phone = ActionRecords.pairingRefused(10, refusedByPhone = true, transport = 2)
        assertEquals(JournalOutcome.SAS_REFUSED, person.outcome)
        assertEquals(JournalOutcome.REFUSED_BY_PHONE, phone.outcome)
        listOf(person, phone).forEach {
            assertEquals(JournalKind.PAIR, it.kind)
            assertTrue(it.texts.isEmpty())
            assertEquals(mapOf(JournalField.TRANSPORT to 2L), it.numbers)
            roundTrips(it)
        }
    }

    @Test
    fun anUnpairSaysWhoDidItAndListsTheWalletsItHeld() {
        val forgot = ActionRecords.unpaired(10, byDesktop = false, "fp01", "Desk", setOf("wi:b", "wi:a", "wi:z"), names::get)
        val gone = ActionRecords.unpaired(10, byDesktop = true, "fp01", null, emptySet(), names::get)
        assertEquals(JournalOutcome.FORGOTTEN, forgot.outcome)
        assertEquals(JournalOutcome.UNPAIRED_BY_DESKTOP, gone.outcome)
        assertEquals(
            listOf(
                mapOf(JournalField.WALLET_ID to "wi:a", JournalField.WALLET_NAME to "Main"),
                mapOf(JournalField.WALLET_ID to "wi:b", JournalField.WALLET_NAME to "Cold"),
                mapOf(JournalField.WALLET_ID to "wi:z"),
            ),
            forgot.items.map { it.texts },
        )
        assertEquals("a name the roster could not give is left out", mapOf(JournalField.PEER_ID to "fp01"), gone.texts)
        roundTrips(forgot)
        roundTrips(gone)
    }

    @Test
    fun aGrantWithOneWalletAddedAndOneRemovedWritesExactlyTwoEntries() {
        val rs = ActionRecords.bindingsChanged(10, "fp01", "Desk", setOf("wi:a", "wi:c"), setOf("wi:b", "wi:c"), names::get)
        assertEquals(
            listOf(JournalOutcome.SHARED to "wi:b", JournalOutcome.WITHDRAWN_BY_PERSON to "wi:a"),
            rs.map { it.outcome to it.texts[JournalField.WALLET_ID] },
        )
        rs.forEach {
            assertEquals(JournalKind.WALLET_SHARE, it.kind)
            assertEquals("fp01", it.texts[JournalField.PEER_ID])
            assertEquals("Desk", it.texts[JournalField.PEER_NAME])
            assertEquals(names[it.texts[JournalField.WALLET_ID]], it.texts[JournalField.WALLET_NAME])
            roundTrips(it)
        }
        assertTrue(ActionRecords.bindingsChanged(10, "fp01", "Desk", setOf("wi:a"), setOf("wi:a"), names::get).isEmpty())
    }

    @Test
    fun aDesktopsUnbindIsItsOwnOutcome() {
        val r = ActionRecords.withdrawnByDesktop(10, "wi:a", "Main", "fp01", "Desk")
        assertEquals(JournalKind.WALLET_SHARE to JournalOutcome.WITHDRAWN_BY_DESKTOP, r.kind to r.outcome)
        roundTrips(r)
    }

    @Test
    fun aCreatedAndAnImportedWalletAreToldApart() {
        val created = ActionRecords.walletAdded(10, imported = false, "wi:a", "Main", "BIP-39")
        val imported = ActionRecords.walletAdded(10, imported = true, "wi:a", "Main", "BIP-39")
        assertEquals(JournalOutcome.CREATED, created.outcome)
        assertEquals(JournalOutcome.IMPORTED, imported.outcome)
        assertEquals(
            mapOf(JournalField.WALLET_ID to "wi:a", JournalField.WALLET_NAME to "Main", JournalField.SEED_MODE to "BIP-39"),
            created.texts,
        )
        roundTrips(created)
        roundTrips(imported)
    }

    @Test
    fun aRenameKeepsBothNamesAndIsNotImportant() {
        val r = ActionRecords.walletRenamed(10, "wi:a", "Main", "Daily")
        assertEquals(
            mapOf(JournalField.WALLET_ID to "wi:a", JournalField.OLD_NAME to "Main", JournalField.NEW_NAME to "Daily"),
            r.texts,
        )
        assertFalse(r.important)
        roundTrips(r)
    }

    @Test
    fun aColdAndAHotMarkNameTheWalletAndItsNewStateAndAreNotImportant() {
        val cold = ActionRecords.walletMarked(10, "wi:a", "Main", cold = true)
        val hot = ActionRecords.walletMarked(11, "wi:a", "Main", cold = false)
        assertEquals(JournalKind.WALLET_MARK to JournalOutcome.MARKED_COLD, cold.kind to cold.outcome)
        assertEquals(JournalKind.WALLET_MARK to JournalOutcome.MARKED_HOT, hot.kind to hot.outcome)
        assertEquals(mapOf(JournalField.WALLET_ID to "wi:a", JournalField.WALLET_NAME to "Main"), cold.texts)
        assertFalse(cold.important)
        assertFalse(hot.important)
        roundTrips(cold)
        roundTrips(hot)
    }

    @Test
    fun aDeletionNamesTheWallet() {
        val r = ActionRecords.walletDeleted(10, "wi:a", "Main")
        assertEquals(JournalKind.WALLET_DELETE to JournalOutcome.DELETED, r.kind to r.outcome)
        assertEquals(mapOf(JournalField.WALLET_ID to "wi:a", JournalField.WALLET_NAME to "Main"), r.texts)
        roundTrips(r)
    }

    @Test
    fun aLockoutAndAResetKeepOnlyNumbers() {
        val lockout = ActionRecords.lockedOut(10, 5, 30_000)
        val reset = ActionRecords.storageReset(10, 1, 2, 2)
        assertEquals(mapOf(JournalField.FAILURES to 5L, JournalField.WAIT_MS to 30_000L), lockout.numbers)
        assertEquals(
            mapOf(JournalField.EPOCH_FOUND to 1L, JournalField.EPOCH_WRITTEN to 2L, JournalField.COUNT to 2L),
            reset.numbers,
        )
        listOf(lockout, reset).forEach {
            assertTrue(it.texts.isEmpty())
            assertTrue(it.kind in ActionJournal.PENDING_KINDS)
            roundTrips(it)
        }
    }

    @Test
    fun recordingQuietlySwallowsAFaultAndNoJournal() {
        val sink = RecordingJournalSink()
        recordQuietly({ sink }) { throw IllegalStateException("a builder fault") }
        recordQuietly({ throw IllegalStateException("no sink") }) { ActionRecords.walletDeleted(10, "wi:a", "Main") }
        recordQuietly({ null }) { ActionRecords.walletDeleted(10, "wi:a", "Main") }
        assertTrue(sink.entries.isEmpty())
        recordQuietly({ sink }) { ActionRecords.walletDeleted(10, "wi:a", "Main") }
        assertNull(sink.entries.single().record.texts[JournalField.PEER_ID])
    }
}
