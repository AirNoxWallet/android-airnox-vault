package app.airnox.vault

import app.airnox.vault.ui.lock.UnlockOutcome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** One boot-unlock attempt: what it keeps when the vault opens, and what it closes on every other way out. */
class VaultUnlockAttemptTest {
    private var closed = 0
    private var kept: CharArray? = null

    private fun wiped(password: CharArray) = password.all { it == '\u0000' }

    @Test
    fun `an attempt cancelled after the open had opened a seed closes the seeds and wipes the password`() = runBlocking {
        val password = "pw".toCharArray()
        lateinit var attempt: Job
        attempt = launch {
            attemptUnlock(
                password,
                // A recreation lands during the decrypt: the block finishes, and withContext then throws.
                open = { withContext(Dispatchers.Default) { attempt.cancel(); UnlockOutcome.OPENED } },
                keep = { kept = it },
                closeSeeds = { closed++ },
            )
        }
        attempt.join()
        assertTrue(attempt.isCancelled)
        assertNull("the vault did not open", kept)
        assertEquals("every seed closed", 1, closed)
        assertTrue(wiped(password))
    }

    @Test
    fun `a refused attempt closes the seeds and wipes the password`() = runBlocking {
        val password = "pw".toCharArray()
        val outcome = attemptUnlock(password, { UnlockOutcome.WRONG_PASSWORD }, { kept = it }, { closed++ })
        assertEquals(UnlockOutcome.WRONG_PASSWORD, outcome)
        assertNull(kept)
        assertEquals(1, closed)
        assertTrue(wiped(password))
    }

    @Test
    fun `an opened attempt keeps the password for the session and closes nothing`() = runBlocking {
        val password = "pw".toCharArray()
        val outcome = attemptUnlock(password, { UnlockOutcome.OPENED }, { kept = it }, { closed++ })
        assertEquals(UnlockOutcome.OPENED, outcome)
        assertSame(password, kept)
        assertEquals(0, closed)
        assertEquals("pw", String(password))
    }

    @Test
    fun `a second attempt opens only once the first has closed what it opened`() = runBlocking {
        val order = java.util.Collections.synchronizedList(mutableListOf<String>())
        val decrypting = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val first = launch(Dispatchers.Default) {
            attemptUnlock(
                "a".toCharArray(),
                open = { order += "open a"; decrypting.complete(Unit); release.await(); UnlockOutcome.WRONG_PASSWORD },
                keep = {},
                closeSeeds = { order += "close a" },
            )
        }
        decrypting.await()
        val second = launch(Dispatchers.Default) {
            attemptUnlock(
                "b".toCharArray(),
                open = { order += "open b"; UnlockOutcome.OPENED },
                keep = {},
                closeSeeds = { order += "close b" },
            )
        }
        delay(200L)
        assertEquals("the second waits for the first", listOf("open a"), order.toList())
        release.complete(Unit)
        joinAll(first, second)
        assertEquals(listOf("open a", "close a", "open b"), order.toList())
    }

    @Test
    fun `an attempt cancelled while it waits for an earlier one wipes its password and opens nothing`() = runBlocking {
        val decrypting = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val first = async(Dispatchers.Default) {
            attemptUnlock(
                "a".toCharArray(),
                open = { decrypting.complete(Unit); release.await(); UnlockOutcome.WRONG_PASSWORD },
                keep = {},
                closeSeeds = {},
            )
        }
        decrypting.await()
        val password = "b".toCharArray()
        var opened = false
        // Undispatched: it runs here until it suspends in the wait, so the cancel below always lands there.
        val second = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
            attemptUnlock(password, open = { opened = true; UnlockOutcome.OPENED }, keep = { kept = it }, closeSeeds = {})
        }
        second.cancel()
        second.join()
        assertTrue("the waiting attempt's password is wiped", wiped(password))
        assertFalse("the waiting attempt never opened", opened)
        assertNull(kept)
        release.complete(Unit)
        assertEquals(UnlockOutcome.WRONG_PASSWORD, first.await())
    }
}
