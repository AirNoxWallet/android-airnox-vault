package app.airnox.vault.ui.lock

import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.suspendCancellableCoroutine
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The lock screen's presenter: a password is handed over once, only when an attempt may start, and is wiped
 * whenever it is not; each outcome leaves its notice or none; a terminal outcome ends the attempts; the throttle's
 * wait is read at the start and after every attempt and counted down to the second, with Unlock off until it ends. */
class LockControllerTest {

    /** Seams that answer each attempt when the test says, and owe the wait the test sets. */
    private class HeldSeams : LockSeams {
        val tried = mutableListOf<String>()
        val handed = mutableListOf<CharArray>()
        var answer = CompletableDeferred<UnlockOutcome>()
        var owedMs = 0L
        var waitReads = 0
        var reading: CompletableDeferred<Long>? = null

        override suspend fun unlock(password: CharArray): UnlockOutcome {
            tried += String(password)
            handed += password
            return answer.await()
        }

        override suspend fun waitMs(): Long {
            waitReads++
            return reading?.also { reading = null }?.await() ?: owedMs
        }

        fun answer(outcome: UnlockOutcome) {
            answer.complete(outcome)
            answer = CompletableDeferred()
        }
    }

    /** A clock that moves only when the test advances it; a pause waits for that and records its length. */
    private class StepClock : LockClock {
        var time = 50_000L
        val pauses = mutableListOf<Long>()
        private var waiting: Continuation<Unit>? = null

        override fun now(): Long = time

        override suspend fun pause(ms: Long) = suspendCancellableCoroutine { pauses += ms; waiting = it }

        fun advance(ms: Long) {
            time += ms
            waiting?.let { waiting = null; it.resume(Unit) }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val seams = HeldSeams()
    private val clock = StepClock()

    @After
    fun tearDown() = scope.cancel()

    private fun controller() = LockController(seams, scope, clock).also { it.started() }

    private fun LockController.typeAndUnlock(password: String): CharArray =
        password.toCharArray().also { passwordEdited(true); unlock(it) }

    private fun CharArray.isWiped() = all { it == '\u0000' }

    @Test
    fun unlockWaitsForAPassword() {
        val controller = controller()
        assertFalse("nothing typed", controller.current.canUnlock)
        controller.passwordEdited(true)
        assertTrue(controller.current.canUnlock)
        controller.passwordEdited(false)
        assertFalse("emptied again", controller.current.canUnlock)
    }

    @Test
    fun aPasswordIsHandedOverOnceAndUnlockIsOffWhileItIsTried() {
        val controller = controller()
        controller.typeAndUnlock("correct horse")
        assertEquals(listOf("correct horse"), seams.tried)
        assertTrue(controller.current.verifying)
        assertFalse("one attempt at a time", controller.current.canUnlock)
        val second = controller.typeAndUnlock("second")
        assertEquals("a second press while one runs is not tried", listOf("correct horse"), seams.tried)
        assertTrue("and its password is wiped", second.isWiped())
        seams.answer(UnlockOutcome.OPENED)
        assertFalse(controller.current.verifying)
        assertNull("an open vault says nothing", controller.current.outcome)
        assertFalse("the seam owns the password it was handed", seams.handed.single().isWiped())
    }

    @Test
    fun eachOutcomeLeavesItsNoticeOrNone() {
        val expected = mapOf(
            UnlockOutcome.OPENED to null,
            UnlockOutcome.AUTH_CANCELLED to null,
            UnlockOutcome.WRONG_PASSWORD to UnlockOutcome.WRONG_PASSWORD,
            UnlockOutcome.AUTH_ERROR to UnlockOutcome.AUTH_ERROR,
            UnlockOutcome.OUT_OF_MEMORY to UnlockOutcome.OUT_OF_MEMORY,
            UnlockOutcome.THROTTLED to UnlockOutcome.THROTTLED,
            UnlockOutcome.VAULT_UNAVAILABLE to UnlockOutcome.VAULT_UNAVAILABLE,
            UnlockOutcome.VAULT_DAMAGED to UnlockOutcome.VAULT_DAMAGED,
            UnlockOutcome.VAULT_OLD_FORMAT to UnlockOutcome.VAULT_OLD_FORMAT,
            UnlockOutcome.VAULT_KEY_LOST to UnlockOutcome.VAULT_KEY_LOST,
        )
        assertEquals(UnlockOutcome.entries.toSet(), expected.keys)
        expected.forEach { (outcome, notice) ->
            val controller = controller()
            controller.typeAndUnlock("pw")
            seams.answer(outcome)
            assertEquals(outcome.name, notice, controller.current.outcome)
        }
    }

    @Test
    fun aRetryableOutcomeLetsThePersonTryAgain() {
        listOf(UnlockOutcome.WRONG_PASSWORD, UnlockOutcome.AUTH_CANCELLED, UnlockOutcome.AUTH_ERROR, UnlockOutcome.OUT_OF_MEMORY)
            .forEach { outcome ->
                val controller = controller()
                controller.typeAndUnlock("first")
                seams.answer(outcome)
                assertTrue(outcome.name, controller.current.canUnlock)
                seams.tried.clear()
                controller.typeAndUnlock("again")
                assertEquals(outcome.name, listOf("again"), seams.tried)
                seams.answer(UnlockOutcome.OPENED)
            }
    }

    @Test
    fun aVaultThatCannotOpenEndsTheAttempts() {
        listOf(
            UnlockOutcome.VAULT_UNAVAILABLE,
            UnlockOutcome.VAULT_DAMAGED,
            UnlockOutcome.VAULT_OLD_FORMAT,
            UnlockOutcome.VAULT_KEY_LOST,
        ).forEach { outcome ->
            val controller = controller()
            controller.typeAndUnlock("pw")
            seams.answer(outcome)
            assertTrue(outcome.name, controller.current.terminal)
            assertFalse(outcome.name, controller.current.canUnlock)
            seams.tried.clear()
            val refused = controller.typeAndUnlock("again")
            assertEquals(outcome.name, emptyList<String>(), seams.tried)
            assertTrue(outcome.name, refused.isWiped())
        }
    }

    @Test
    fun onlyAnOutcomeWhoseWayOutIsAWipeSaysWhereToClearStorage() {
        val wipes = setOf(UnlockOutcome.VAULT_OLD_FORMAT, UnlockOutcome.VAULT_KEY_LOST)
        UnlockOutcome.entries.forEach { outcome ->
            assertEquals(outcome.name, outcome in wipes, LockState(outcome = outcome).wipeAdvised)
        }
        assertFalse("no notice before an attempt", LockState().wipeAdvised)
    }

    @Test
    fun anEmptyPasswordIsNotTried() {
        val controller = controller()
        controller.passwordEdited(true)
        controller.unlock(CharArray(0))
        assertEquals(emptyList<String>(), seams.tried)
        assertFalse(controller.current.verifying)
    }

    @Test
    fun theWaitIsCountedDownToTheSecondAndUnlockIsOffUntilItEnds() {
        seams.owedMs = 2_500L
        val controller = controller()
        controller.passwordEdited(true)
        assertEquals(3L, controller.current.waitSeconds)
        assertFalse(controller.current.canUnlock)
        val early = controller.typeAndUnlock("early")
        assertEquals("nothing is tried during the wait", emptyList<String>(), seams.tried)
        assertTrue("and the password is wiped", early.isWiped())
        clock.advance(1_000L)
        assertEquals(2L, controller.current.waitSeconds)
        clock.advance(1_000L)
        assertEquals(1L, controller.current.waitSeconds)
        clock.advance(500L)
        assertEquals(0L, controller.current.waitSeconds)
        assertEquals("each pause at most a second, the last what is left", listOf(1_000L, 1_000L, 500L), clock.pauses)
        assertTrue(controller.current.canUnlock)
    }

    @Test
    fun theWaitIsReadAgainAfterEveryAttempt() {
        val controller = controller()
        assertEquals(1, seams.waitReads)
        controller.typeAndUnlock("wrong")
        seams.owedMs = 90_000L
        seams.answer(UnlockOutcome.WRONG_PASSWORD)
        assertEquals(2, seams.waitReads)
        assertEquals(90L, controller.current.waitSeconds)
        assertEquals(LockWait(WaitUnit.MINUTES, 2), controller.current.wait)
        assertFalse(controller.current.canUnlock)
    }

    @Test
    fun aSlowFirstReadingGivesWayToTheOneAfterAnAttempt() {
        val slow = CompletableDeferred<Long>()
        seams.reading = slow
        val controller = controller()
        controller.typeAndUnlock("pw")
        seams.answer(UnlockOutcome.WRONG_PASSWORD)
        assertEquals(2, seams.waitReads)
        slow.complete(30_000L)
        assertEquals("the older reading is dropped", 0L, controller.current.waitSeconds)
        assertTrue(controller.current.canUnlock)
    }

    @Test
    fun aWaitTheReadingOutlivedIsNoWait() {
        // A wait read as already over (a slow read of the ledger) leaves Unlock on, never a negative count.
        seams.owedMs = -3_000L
        val controller = controller()
        controller.passwordEdited(true)
        assertEquals(0L, controller.current.waitSeconds)
        assertTrue(controller.current.canUnlock)
    }

    @Test
    fun theWaitIsReadInSecondsUpToAMinuteAndInWholeMinutesAbove() {
        assertNull(LockState(waitSeconds = 0L).wait)
        assertEquals(LockWait(WaitUnit.SECONDS, 1), LockState(waitSeconds = 1L).wait)
        assertEquals(LockWait(WaitUnit.SECONDS, 60), LockState(waitSeconds = 60L).wait)
        assertEquals(LockWait(WaitUnit.MINUTES, 2), LockState(waitSeconds = 61L).wait)
        assertEquals(LockWait(WaitUnit.MINUTES, 2), LockState(waitSeconds = 120L).wait)
        assertEquals(LockWait(WaitUnit.MINUTES, 3), LockState(waitSeconds = 121L).wait)
    }

    @Test
    fun aGoneScreenTriesNothingAndWipesThePassword() {
        val controller = controller()
        scope.cancel()
        val password = controller.typeAndUnlock("late")
        assertEquals(emptyList<String>(), seams.tried)
        assertTrue(password.isWiped())
        assertFalse(controller.current.verifying)
    }

    @Test
    fun theHandedPasswordIsTheTypedOne() {
        val controller = controller()
        controller.typeAndUnlock("pässwörd 1")
        assertArrayEquals("pässwörd 1".toCharArray(), seams.handed.single())
    }

    @Test
    fun theWaitIsReadWhenTheScreenStartsNotWhenItIsBuilt() {
        val controller = LockController(seams, scope, clock)
        assertEquals("built behind a background lock, the device may be locked", 0, seams.waitReads)
        controller.started()
        assertEquals(1, seams.waitReads)
        controller.started()
        assertEquals(2, seams.waitReads)
    }
}
