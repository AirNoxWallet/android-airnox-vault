package app.airnox.vault.journal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** The "wallet deleted" mark follows the period of use, not whether the wallet is here now. */
class DeletedWalletMarksTest {
    private fun entry(seq: Long, kind: JournalKind, outcome: JournalOutcome, wallet: String?) = JournalEntry(
        seq,
        JournalRecord.of(seq, kind, outcome, texts = wallet?.let { mapOf(JournalField.WALLET_ID to it) } ?: emptyMap()),
    )

    private fun marks(entries: List<JournalEntry>, live: Set<String>): List<Boolean> {
        val m = DeletedWalletMarks(live)
        return entries.sortedByDescending { it.seq }.map { m.greyed(it) }.reversed()
    }

    @Test
    fun `delete, re-add, a new entry - the old ones grey, the new one not`() {
        val history = listOf(
            entry(0, JournalKind.WALLET_ADD, JournalOutcome.CREATED, "wi:a"),
            entry(1, JournalKind.TX_SIGN, JournalOutcome.SIGNED, "wi:a"),
            entry(2, JournalKind.WALLET_DELETE, JournalOutcome.DELETED, "wi:a"),
            entry(3, JournalKind.WALLET_ADD, JournalOutcome.IMPORTED, "wi:a"),
            entry(4, JournalKind.TX_SIGN, JournalOutcome.SIGNED, "wi:a"),
        )
        assertEquals(listOf(true, true, true, false, false), marks(history, live = setOf("wi:a")))
    }

    @Test
    fun `a wallet not live now is grey without its delete entry, and an entry without a wallet never is`() {
        val history = listOf(
            entry(0, JournalKind.TX_SIGN, JournalOutcome.SIGNED, "wi:gone"),
            entry(1, JournalKind.TX_SIGN, JournalOutcome.SIGNED, "wi:b"),
            entry(2, JournalKind.UNLOCK_LOCKOUT, JournalOutcome.LOCKED_OUT, null),
        )
        assertEquals(listOf(true, false, false), marks(history, live = setOf("wi:b")))
    }

    @Test
    fun `the marks carry across pages and refuse entries out of order`() {
        val m = DeletedWalletMarks(setOf("wi:a"))
        assertEquals(true, m.greyed(entry(9, JournalKind.WALLET_DELETE, JournalOutcome.DELETED, "wi:a")))
        assertEquals(true, m.greyed(entry(4, JournalKind.TX_SIGN, JournalOutcome.SIGNED, "wi:a")))
        assertThrows(IllegalArgumentException::class.java) {
            m.greyed(entry(5, JournalKind.TX_SIGN, JournalOutcome.SIGNED, "wi:a"))
        }
    }
}
