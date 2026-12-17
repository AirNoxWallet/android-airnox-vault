package app.airnox.vault.ui.onboarding

import androidx.biometric.BiometricPrompt
import app.airnox.vault.crypto.KdfMemoryException
import app.airnox.vault.wallet.BiometricAuthException
import app.airnox.vault.wallet.VaultSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The commit's outcomes and its cancellation. A cancelled commit ends in no outcome and logs no failure, wherever
 * it lands; the frame is wiped on every exit; the draft's secrets go with a commit or a cancellation and stay for
 * a retry. A held wallet id is refused before the seal; a cold wallet gets no session open after the store. */
class WalletCommitTest {

    /** Where a [FakeDevice] waits for its test, or what it throws there. */
    private enum class Step { WALLET_ID, SEAL, STORE, OPEN }

    /** [held]: the device already holds the draft's wallet id. */
    private class FakeDevice(
        private val waitAt: Step? = null,
        private val throwAt: Pair<Step, Exception>? = null,
        private val held: Boolean = false,
    ) : CommitDevice {
        val reached = CompletableDeferred<Step>()
        val frame = ByteArray(32) { 7 }
        var seals = 0
        var stores = 0
        var opens = 0
        var storedCold: Boolean? = null

        private suspend fun at(step: Step) {
            throwAt?.let { (where, e) -> if (where == step) throw e }
            if (waitAt == step) {
                reached.complete(step)
                awaitCancellation()
            }
        }

        override suspend fun walletId(draft: OnboardingDraft): String = "wi:test".also { at(Step.WALLET_ID) }
        override fun holds(walletId: String) = held
        override suspend fun seal(password: CharArray, draft: OnboardingDraft): ByteArray {
            seals++
            return frame.also { at(Step.SEAL) }
        }
        override suspend fun store(walletId: String, draft: OnboardingDraft, frame: ByteArray) {
            at(Step.STORE)
            stores++
            storedCold = draft.cold
        }
        override suspend fun openSession(walletId: String, password: CharArray, frame: ByteArray) {
            opens++
            at(Step.OPEN)
        }
    }

    private val logged = mutableListOf<String>()

    private fun firstRunDraft() = OnboardingDraft().apply {
        passwordTyped("first-run-password".toCharArray())
        mnemonic = listOf("abandon", "ability", "zoo")
        passphrase = "extra"
        walletName = "Vault"
    }

    private fun assertWiped(draft: OnboardingDraft) {
        assertEquals(0, draft.password.size)
        assertEquals(emptyList<String>(), draft.mnemonic)
        assertEquals("", draft.passphrase)
    }

    private fun assertKept(draft: OnboardingDraft) {
        assertEquals("first-run-password", draft.password.concatToString())
        assertEquals(listOf("abandon", "ability", "zoo"), draft.mnemonic)
    }

    /** Runs a commit, cancels it once [device] waits at its step, and returns the outcome it reached, if any. */
    private fun cancelledAt(draft: OnboardingDraft, device: FakeDevice): CommitOutcome? = runBlocking {
        var outcome: CommitOutcome? = null
        val job = launch { outcome = commitWallet(draft, device) { logged += it } }
        // A commit that ends without reaching the step fails the case instead of leaving the await hung.
        job.invokeOnCompletion {
            device.reached.completeExceptionally(AssertionError("ended in $outcome, never waited"))
        }
        device.reached.await()
        job.cancel()
        job.join()
        outcome
    }

    private fun commit(draft: OnboardingDraft, device: FakeDevice) = runBlocking {
        commitWallet(draft, device) { logged += it }
    }

    @After
    fun tearDown() {
        VaultSession.close()
    }

    @Test
    fun `a cancel during the post-store open ends in no outcome, logs no failure and wipes the secrets`() {
        val draft = firstRunDraft()
        val device = FakeDevice(waitAt = Step.OPEN)
        assertNull("no outcome after a cancel", cancelledAt(draft, device))
        assertEquals("stored once", 1, device.stores)
        assertEquals(emptyList<String>(), logged)
        assertWiped(draft)
        assertArrayEquals(ByteArray(32), device.frame)
        assertTrue("the password was handed to the vault before the open", VaultSession.isOpen)
    }

    @Test
    fun `a cancel during the derivation ends in no outcome and is not a failed derivation`() {
        val draft = firstRunDraft()
        assertNull(cancelledAt(draft, FakeDevice(waitAt = Step.WALLET_ID)))
        assertEquals(emptyList<String>(), logged)
        assertWiped(draft)
        assertFalse("nothing handed over", VaultSession.isOpen)
    }

    @Test
    fun `a cancel during the seal ends in no outcome and is not a failed seal`() {
        val draft = firstRunDraft()
        assertNull(cancelledAt(draft, FakeDevice(waitAt = Step.SEAL)))
        assertEquals(emptyList<String>(), logged)
        assertWiped(draft)
    }

    @Test
    fun `a cancel during the store ends in no outcome, is not a failed seal and wipes the frame`() {
        val draft = firstRunDraft()
        val device = FakeDevice(waitAt = Step.STORE)
        assertNull(cancelledAt(draft, device))
        assertEquals(emptyList<String>(), logged)
        assertWiped(draft)
        assertArrayEquals(ByteArray(32), device.frame)
        assertEquals("nothing stored", 0, device.stores)
        assertFalse("nothing handed over", VaultSession.isOpen)
    }

    @Test
    fun `a commit hands the password over, opens the session and wipes the secrets`() {
        val draft = firstRunDraft()
        val device = FakeDevice()
        assertEquals(CommitOutcome.Committed, commit(draft, device))
        assertEquals(1, device.stores)
        assertEquals(1, device.opens)
        assertEquals("first-run-password", VaultSession.appPassword?.concatToString())
        assertWiped(draft)
        assertArrayEquals(ByteArray(32), device.frame)
    }

    @Test
    fun `a failed open after the store still commits, and says so in the log`() {
        val draft = firstRunDraft()
        val device = FakeDevice(throwAt = Step.OPEN to IllegalStateException("no memory"))
        assertEquals(CommitOutcome.Committed, commit(draft, device))
        assertEquals(1, logged.size)
        assertTrue(logged.single(), logged.single().startsWith("post-seal session open failed"))
        assertWiped(draft)
    }

    @Test
    fun `a failure before the store keeps the draft for a retry and wipes the frame`() {
        val cases = listOf(
            Step.WALLET_ID to IllegalArgumentException("bad phrase") to CommitOutcome.Failed(memory = false),
            Step.SEAL to KdfMemoryException("no memory") to CommitOutcome.Failed(memory = true),
            Step.STORE to IllegalStateException("keystore") to CommitOutcome.Failed(memory = false),
            Step.STORE to BiometricAuthException(BiometricPrompt.ERROR_LOCKOUT, "locked out") to
                CommitOutcome.Failed(memory = false),
            Step.STORE to BiometricAuthException(BiometricPrompt.ERROR_USER_CANCELED, "cancelled") to CommitOutcome.Dismissed,
        )
        for ((fault, expected) in cases) {
            VaultSession.close()
            val draft = firstRunDraft()
            val device = FakeDevice(throwAt = fault)
            assertEquals("after ${fault.second}", expected, commit(draft, device))
            assertKept(draft)
            // Only the store holds a frame the commit made.
            if (fault.first == Step.STORE) assertArrayEquals("the frame wiped after ${fault.second}", ByteArray(32), device.frame)
            assertFalse("nothing handed over after ${fault.second}", VaultSession.isOpen)
        }
    }

    @Test
    fun `a wallet the device holds is refused before anything is sealed or stored, and the draft is kept`() {
        val draft = firstRunDraft()
        val device = FakeDevice(held = true)
        assertEquals(CommitOutcome.Duplicate, commit(draft, device))
        assertEquals("nothing sealed", 0, device.seals)
        assertEquals("nothing stored", 0, device.stores)
        assertEquals("nothing opened", 0, device.opens)
        assertEquals(emptyList<String>(), logged)
        assertKept(draft)
        assertFalse("nothing handed over", VaultSession.isOpen)
    }

    @Test
    fun `a cold wallet is stored cold and not opened after the seal, a hot one is opened`() {
        for (cold in listOf(true, false)) {
            VaultSession.close()
            val draft = firstRunDraft().apply { this.cold = cold }
            val device = FakeDevice()
            assertEquals("cold=$cold", CommitOutcome.Committed, commit(draft, device))
            assertEquals("cold=$cold stored once", 1, device.stores)
            assertEquals("cold=$cold stored as such", cold, device.storedCold)
            assertEquals("cold=$cold post-seal opens", if (cold) 0 else 1, device.opens)
            assertTrue("cold=$cold password handed over", VaultSession.isOpen)
            assertWiped(draft)
        }
    }

    @Test
    fun `adding a wallet borrows the open session's password and leaves the session to it`() {
        VaultSession.open("vault-password".toCharArray())
        val draft = OnboardingDraft().apply { mnemonic = listOf("abandon", "ability", "zoo") }
        assertEquals(CommitOutcome.Committed, commit(draft, FakeDevice()))
        assertEquals("vault-password", VaultSession.appPassword?.concatToString())
    }
}
