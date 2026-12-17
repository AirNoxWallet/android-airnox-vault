package app.airnox.vault.ui.lock

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** What the lock screen asks of its host: an attempt, and the throttle's wait. The host's run the vault's password
 * check and the device prompt off the main thread; a test's answer what it is told to. */
interface LockSeams {
    /** Tries [password], which it owns from the call on (keeps it, or wipes it), and says what came of it. */
    suspend fun unlock(password: CharArray): UnlockOutcome

    /** How long the next attempt must wait, in milliseconds; 0 for none. */
    suspend fun waitMs(): Long
}

/** The lock screen's time: the monotonic now, and a pause the countdown waits out between its readings. */
interface LockClock {
    fun now(): Long
    suspend fun pause(ms: Long)
}

/** The unit the throttle's wait is read out in. */
enum class WaitUnit { SECONDS, MINUTES }

/** The throttle's wait as the screen reads it out: [count] of [unit]. */
data class LockWait(val unit: WaitUnit, val count: Int)

/** What the lock screen shows: whether a password is typed, an attempt is running, the last attempt's outcome
 * worth a notice (never [UnlockOutcome.OPENED] or [UnlockOutcome.AUTH_CANCELLED]), and the throttle's wait. */
data class LockState(
    val hasPassword: Boolean = false,
    val verifying: Boolean = false,
    val outcome: UnlockOutcome? = null,
    val waitSeconds: Long = 0L,
) {
    /** The hardware key or the sealed seed cannot be opened, is gone, or is of an earlier format: no password will do. */
    val terminal: Boolean
        get() = outcome == UnlockOutcome.VAULT_UNAVAILABLE || outcome == UnlockOutcome.VAULT_DAMAGED ||
            outcome == UnlockOutcome.VAULT_OLD_FORMAT || outcome == UnlockOutcome.VAULT_KEY_LOST

    /** The way out is clearing the app's storage: the screen also says where it is and what it erases. */
    val wipeAdvised: Boolean
        get() = outcome == UnlockOutcome.VAULT_OLD_FORMAT || outcome == UnlockOutcome.VAULT_KEY_LOST

    /** Whether an attempt may start now: no attempt running, none forbidden, and no wait owed. */
    val canTry: Boolean get() = !verifying && !terminal && waitSeconds == 0L

    /** Whether Unlock is offered: an attempt may start and a password is typed. */
    val canUnlock: Boolean get() = canTry && hasPassword

    /** The wait read out: in seconds up to a minute, above it in whole minutes rounded up; null for none. */
    val wait: LockWait?
        get() = when {
            waitSeconds <= 0L -> null
            waitSeconds > 60L -> LockWait(WaitUnit.MINUTES, ((waitSeconds + 59L) / 60L).toInt())
            else -> LockWait(WaitUnit.SECONDS, waitSeconds.toInt())
        }
}

/** The lock screen's presenter. [unlock] takes the typed password as an array and hands it to [seams] when an
 * attempt may start, else wipes it at once; one attempt runs at a time, and a terminal outcome ends them. */
class LockController(
    private val seams: LockSeams,
    private val scope: CoroutineScope,
    private val clock: LockClock,
) {
    private val mutable = MutableStateFlow(LockState())
    private var countdown: Job? = null

    val state: StateFlow<LockState> = mutable.asStateFlow()
    val current: LockState get() = state.value

    /** The screen is in front of the person: the throttle's wait is read again. Never read while the screen is
     * built behind a background lock, where the device may be locked and the throttle unreadable. */
    fun started() = countDown()

    /** The field now holds a password, or is empty. */
    fun passwordEdited(present: Boolean) {
        mutable.update { it.copy(hasPassword = present) }
    }

    /** Tries [password], which this owns from the call on: an empty one, or one that may not be tried now, is wiped. */
    fun unlock(password: CharArray) {
        if (password.isEmpty() || !current.canTry || !scope.isActive) {
            password.fill('\u0000')
            return
        }
        mutable.update { it.copy(verifying = true, outcome = null) }
        scope.launch {
            val outcome = seams.unlock(password)
            val shown = outcome.takeIf { it != UnlockOutcome.OPENED && it != UnlockOutcome.AUTH_CANCELLED }
            mutable.update { it.copy(verifying = false, outcome = shown) }
            countDown()
        }
    }

    // The wait the throttle owes, read now and counted down to the second; a new reading replaces the last.
    private fun countDown() {
        countdown?.cancel()
        countdown = scope.launch {
            val owed = seams.waitMs()
            val until = clock.now() + owed
            while (true) {
                val left = until - clock.now()
                mutable.update { it.copy(waitSeconds = ((left + 999L) / 1000L).coerceAtLeast(0L)) }
                if (left <= 0L) break
                clock.pause(left.coerceAtMost(1000L))
            }
        }
    }
}
