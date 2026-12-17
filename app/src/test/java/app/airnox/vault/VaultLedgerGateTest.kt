package app.airnox.vault

import app.airnox.vault.ui.lock.UnlockOutcome
import app.airnox.vault.wallet.AttemptLedgerStore
import app.airnox.vault.wallet.AttemptRecord
import app.airnox.vault.wallet.LedgerLockedException
import app.airnox.vault.wallet.ThrottleClock
import app.airnox.vault.wallet.UnlockThrottle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.IOException

/** The attempt ledger's word on a boot unlock, before the prompt (the wait) and before the decrypt (the count): a
 * ledger the locked device cannot open ends the attempt with nothing shown, never the final "vault unavailable";
 * any other refusal stays final. */
class VaultLedgerGateTest {
    private class Store(var record: AttemptRecord? = null) : AttemptLedgerStore {
        var locked = false
        var unwritable = false
        var writes = 0
        override fun read(): AttemptRecord? {
            if (locked) throw LedgerLockedException()
            return record
        }
        override fun write(record: AttemptRecord) {
            if (locked) throw LedgerLockedException()
            if (unwritable) throw IOException("disk full")
            this.record = record
            writes++
        }
    }

    private val clock = object : ThrottleClock {
        override fun elapsedMs() = 1_000_000L
        override fun boot() = 7
    }
    private val logged = mutableListOf<String>()

    private fun gate(store: Store, read: (UnlockThrottle) -> Long): UnlockOutcome? {
        val throttle = UnlockThrottle(store, clock, journal = { null })
        return ledgerGate({ read(throttle) }, log = { logged += it })
    }

    @Test
    fun `a wait the locked device cannot read cancels the attempt with no notice`() {
        val store = Store().apply { locked = true }
        assertEquals(UnlockOutcome.AUTH_CANCELLED, gate(store) { it.remainingMs() })
        assertEquals(listOf("unlock attempt ledger refused: LedgerLockedException"), logged)
    }

    @Test
    fun `a count the locked device cannot write cancels the attempt and counts nothing`() {
        val store = Store(AttemptRecord(2, boot = 7, atElapsedMs = 999_000L)).apply { locked = true }
        assertEquals(UnlockOutcome.AUTH_CANCELLED, gate(store) { it.begin() })
        assertEquals(0, store.writes)
        assertEquals(2, store.record?.failures)
    }

    @Test
    fun `a ledger that cannot be written with the device unlocked refuses for good`() {
        val store = Store().apply { unwritable = true }
        assertEquals(UnlockOutcome.VAULT_UNAVAILABLE, gate(store) { it.begin() })
        // A record from another boot is re-anchored by the wait read, which then fails the same way.
        val older = Store(AttemptRecord(5, boot = 6, atElapsedMs = 1L)).apply { unwritable = true }
        assertEquals(UnlockOutcome.VAULT_UNAVAILABLE, gate(older) { it.remainingMs() })
    }

    @Test
    fun `a wait still owed throttles, and none lets the attempt on`() {
        val owed = Store(AttemptRecord(5, boot = 7, atElapsedMs = 999_000L))
        assertEquals(UnlockOutcome.THROTTLED, gate(owed) { it.remainingMs() })
        assertNull(gate(Store()) { it.remainingMs() })
        assertNull(gate(Store()) { it.begin() })
    }
}
