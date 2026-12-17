package app.airnox.vault.wallet

import app.airnox.vault.journal.ActionJournals
import app.airnox.vault.journal.JournalField
import app.airnox.vault.journal.JournalKind
import app.airnox.vault.journal.JournalOutcome
import app.airnox.vault.journal.RecordingJournalSink
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException

/** The wallet store's entries in the action journal: an added wallet says whether it was created or imported, a
 * rename keeps the old and the new name, a cold or hot mark its new state, a deletion names the wallet, and a
 * change the vault refused writes nothing. */
class WalletStoreJournalTest {
    private val ids = listOf("dddd0000dddd0001", "dddd0000dddd0002")
    private val sink = RecordingJournalSink()

    @Before
    fun setUp() {
        WalletStore.journal = { sink }
        WalletStore.clock = { 77L }
    }

    @After
    fun tearDown() {
        WalletStore.detachForTest()
        WalletStore.journal = { null }
        ids.forEach { WalletStore.remove(it) }
        WalletStore.journal = { ActionJournals.journal }
        WalletStore.clock = System::currentTimeMillis
    }

    @Test
    fun aCreatedAndAnImportedWalletAreToldApart() {
        WalletStore.add(ids[0], "Made", "BIP-39", ByteArray(0), imported = false)
        WalletStore.add(ids[1], "Typed", "Raw HD seed", ByteArray(0), imported = true)
        assertEquals(listOf(JournalOutcome.CREATED, JournalOutcome.IMPORTED), sink.outcomes)
        val r = sink.entries[1].record
        assertEquals(JournalKind.WALLET_ADD, r.kind)
        assertEquals(77L, r.atMs)
        assertEquals(
            mapOf(JournalField.WALLET_ID to ids[1], JournalField.WALLET_NAME to "Typed", JournalField.SEED_MODE to "Raw HD seed"),
            r.texts,
        )
    }

    @Test
    fun aRenameWritesTheOldAndTheNewName() {
        WalletStore.add(ids[0], "Main", "BIP-39", ByteArray(0), imported = false)
        assertTrue(WalletStore.rename(ids[0], "Daily"))
        assertTrue("the same name again is no rename", WalletStore.rename(ids[0], "Daily"))
        assertFalse(WalletStore.rename("eeee0000eeee0000", "Ghost"))
        val r = sink.entries.drop(1).single().record
        assertEquals(JournalKind.WALLET_RENAME to JournalOutcome.RENAMED, r.kind to r.outcome)
        assertEquals(
            mapOf(JournalField.WALLET_ID to ids[0], JournalField.OLD_NAME to "Main", JournalField.NEW_NAME to "Daily"),
            r.texts,
        )
    }

    @Test
    fun aColdAndAHotMarkEachWriteTheWalletAndItsNewState() {
        WalletStore.add(ids[0], "Main", "BIP-39", ByteArray(0), imported = false)
        assertTrue(WalletStore.setCold(ids[0], true))
        assertTrue("the state it already has is no mark", WalletStore.setCold(ids[0], true))
        assertTrue(WalletStore.setCold(ids[0], false))
        assertFalse(WalletStore.setCold("eeee0000eeee0000", true))
        val marks = sink.entries.drop(1).map { it.record }
        assertEquals(listOf(JournalOutcome.MARKED_COLD, JournalOutcome.MARKED_HOT), marks.map { it.outcome })
        assertTrue(marks.all { it.kind == JournalKind.WALLET_MARK && it.atMs == 77L })
        assertTrue(marks.all { it.texts == mapOf(JournalField.WALLET_ID to ids[0], JournalField.WALLET_NAME to "Main") })
    }

    @Test
    fun aMarkTheVaultRefusedOrFailedToWriteWritesNothing() {
        val vault = RefusingVault()
        WalletStore.attach(vault)
        WalletStore.add(ids[0], "Main", "BIP-39", ByteArray(0), imported = false)
        vault.refuse = true
        assertFalse(WalletStore.setCold(ids[0], true))
        vault.refuse = false
        vault.failWrite = true
        assertThrows(IOException::class.java) { WalletStore.setCold(ids[0], true) }
        assertFalse(WalletStore.wallets.first { it.id == ids[0] }.cold)
        assertEquals(listOf(JournalOutcome.CREATED), sink.outcomes)
    }

    @Test
    fun aDeletionNamesTheWalletOnce() {
        WalletStore.add(ids[0], "Main", "BIP-39", ByteArray(0), imported = false)
        WalletStore.remove(ids[0])
        WalletStore.remove(ids[0])
        val r = sink.entries.drop(1).single().record
        assertEquals(JournalKind.WALLET_DELETE to JournalOutcome.DELETED, r.kind to r.outcome)
        assertEquals(mapOf(JournalField.WALLET_ID to ids[0], JournalField.WALLET_NAME to "Main"), r.texts)
    }

    @Test
    fun aDeletionTheVaultRefusedWritesNothing() {
        val vault = RefusingVault()
        WalletStore.attach(vault)
        WalletStore.add(ids[0], "Main", "BIP-39", ByteArray(0), imported = false)
        vault.refuse = true
        assertThrows(IOException::class.java) { WalletStore.remove(ids[0]) }
        assertTrue(WalletStore.wallets.any { it.id == ids[0] })
        assertEquals(listOf(JournalOutcome.CREATED), sink.outcomes)
    }

    @Test
    fun aRenameTheVaultRefusedWritesNothing() {
        val vault = RefusingVault()
        WalletStore.attach(vault)
        WalletStore.add(ids[0], "Main", "BIP-39", ByteArray(0), imported = false)
        vault.refuse = true
        assertFalse(WalletStore.rename(ids[0], "Daily"))
        assertEquals(listOf(JournalOutcome.CREATED), sink.outcomes)
    }

    @Test
    fun noJournalAndAFaultyJournalNeverFailTheChange() {
        WalletStore.journal = { throw IllegalStateException("no journal") }
        WalletStore.add(ids[0], "Main", "BIP-39", ByteArray(0), imported = false)
        assertTrue(WalletStore.rename(ids[0], "Daily"))
        WalletStore.remove(ids[0])
        assertFalse(WalletStore.wallets.any { it.id == ids[0] })
    }

    // An in-memory vault that refuses a rename, a mark and a removal on demand, or fails a mark's write.
    private class RefusingVault : WalletVault {
        var refuse = false
        var failWrite = false
        private val held = linkedMapOf<String, VaultEntry>()
        override fun entries(): List<VaultEntry> = held.values.toList()
        override fun add(id: String, name: String, seedModeLabel: String, sealedSeed: ByteArray, cold: Boolean) =
            VaultEntry(id, name, seedModeLabel, cold).also { held[id] = it }

        override fun setCold(id: String, cold: Boolean): VaultEntry? {
            if (failWrite) throw IOException("the disk refused")
            return if (refuse) null else held[id]?.copy(cold = cold)?.also { held[id] = it }
        }

        override fun rename(id: String, name: String): VaultEntry? =
            if (refuse) null else held[id]?.copy(name = name)?.also { held[id] = it }

        override fun remove(id: String) {
            if (refuse) throw IOException("the disk refused")
            held.remove(id)
        }

        override fun sealedSeed(id: String): ByteArray? = null
    }
}
