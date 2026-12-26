package app.airnox.vault

import android.security.keystore.UserNotAuthenticatedException
import androidx.fragment.app.FragmentActivity
import app.airnox.vault.diag.Log
import app.airnox.vault.ui.lock.UnlockOutcome
import app.airnox.vault.ui.lock.unlockOutcomeOf
import app.airnox.vault.wallet.BiometricAuthException
import app.airnox.vault.wallet.DeviceWallet
import app.airnox.vault.wallet.LedgerLockedException
import app.airnox.vault.wallet.SwksHardwareEnvelope
import app.airnox.vault.wallet.UnlockThrottle
import app.airnox.vault.wallet.WalletSession
import app.airnox.vault.wallet.WalletStore
import app.airnox.vault.wallet.authenticateUser
import app.airnox.vault.wallet.isUserCancel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Opens the native session for [walletId] from its sealed frame, after [auth]. Opening is the password check: one
 * Argon2id decrypt into locked native memory. [throttle] counts the attempt from just before the decrypt. */
internal suspend fun openWalletSession(
    activity: FragmentActivity,
    walletId: String,
    password: CharArray,
    throttle: UnlockThrottle? = null,
    auth: TimeBoundAuth = OwnPrompt { promptOutcome(activity) },
): UnlockOutcome = openSealed(
    wrapped = withContext(Dispatchers.Default) { WalletStore.sealedSeed(walletId) },
    auth = auth,
    unwrap = ::unwrapInWindow,
    check = { frame -> checkedOpen(walletId, password, frame, throttle) },
)

/** How an open authenticates the seed key: null once the person did, else the outcome that ends the open. */
internal fun interface TimeBoundAuth {
    suspend fun authenticate(): UnlockOutcome?
}

/** A user's own open: every [authenticate] runs [prompt], so a window an earlier check opened is never reused. */
internal class OwnPrompt(private val prompt: suspend () -> UnlockOutcome?) : TimeBoundAuth {
    override suspend fun authenticate(): UnlockOutcome? = prompt()
}

/** The boot unlock's one authentication: the first [authenticate] runs [prompt], and every later one returns its
 * answer without a prompt, so the wallets the boot opens after it share the key's window. */
internal class BootWindow(private val prompt: suspend () -> UnlockOutcome?) : TimeBoundAuth {
    private var asked = false
    private var answer: UnlockOutcome? = null

    override suspend fun authenticate(): UnlockOutcome? {
        if (!asked) {
            asked = true
            answer = prompt()
        }
        return answer
    }
}

/** One sealed seed's open: the envelope's format is checked before any prompt, then [auth], then [unwrap], whose
 * null is a lapsed window, then [check] on the inner frame, which is zeroed afterwards. */
internal suspend fun openSealed(
    wrapped: ByteArray?,
    auth: TimeBoundAuth,
    unwrap: (ByteArray) -> ByteArray?,
    check: (ByteArray) -> UnlockOutcome,
    log: (String) -> Unit = { Log.w("SwksVault", it) },
): UnlockOutcome {
    if (wrapped == null) {
        log("vault envelope missing")
        return UnlockOutcome.VAULT_UNAVAILABLE
    }
    if (!SwksHardwareEnvelope.isCurrent(wrapped)) {
        val earlier = SwksHardwareEnvelope.isEarlier(wrapped)
        log(if (earlier) "vault envelope of the earlier format" else "vault envelope of an unknown format")
        return if (earlier) UnlockOutcome.VAULT_OLD_FORMAT else UnlockOutcome.VAULT_UNAVAILABLE
    }
    auth.authenticate()?.let { return it }
    // Kept in hand as well: a cancellation that lands once the key was used drops withContext's result.
    var unwrapped: ByteArray? = null
    val frame = try {
        withContext(Dispatchers.Default) { unwrap(wrapped).also { unwrapped = it } }
    } catch (e: CancellationException) {
        unwrapped?.fill(0)
        throw e
    } catch (e: Exception) {
        log("vault envelope did not open: ${e.javaClass.simpleName}")
        return if (e is SwksHardwareEnvelope.KeyLostException) UnlockOutcome.VAULT_KEY_LOST else UnlockOutcome.VAULT_UNAVAILABLE
    } ?: run {
        log("vault key window lapsed")
        return UnlockOutcome.AUTH_CANCELLED
    }
    try {
        return withContext(Dispatchers.Default) { check(frame) }
    } finally {
        frame.fill(0)
    }
}

// The windowed key's unwrap, with "no authentication inside the window" as null. Blocking.
private fun unwrapInWindow(wrapped: ByteArray): ByteArray? = try {
    SwksHardwareEnvelope.unwrap(wrapped)
} catch (e: UserNotAuthenticatedException) {
    null
}

// The device prompt as an open's outcome: null when the person authenticated. Main thread.
private suspend fun promptOutcome(activity: FragmentActivity): UnlockOutcome? = try {
    authenticateUser(
        activity,
        activity.getString(R.string.biometric_unlock_title),
        activity.getString(R.string.biometric_unlock_subtitle),
        activity.getString(R.string.biometric_cancel),
    )
    null
} catch (e: BiometricAuthException) {
    Log.w("SwksVault", "vault unlock auth failed: ${e.code}")
    if (isUserCancel(e.code)) UnlockOutcome.AUTH_CANCELLED else UnlockOutcome.AUTH_ERROR
}

// The decrypt under the throttle's count: begun before, settled by what the open said. Blocking.
private fun checkedOpen(walletId: String, password: CharArray, frame: ByteArray, throttle: UnlockThrottle?): UnlockOutcome {
    ledgerGate({ throttle?.begin() ?: 0L })?.let { return it }
    val outcome = unlockOutcomeOf(WalletSession.openResult(walletId, password, frame))
    runCatching {
        when (outcome) {
            UnlockOutcome.OPENED -> throttle?.succeeded()
            UnlockOutcome.WRONG_PASSWORD -> throttle?.failed() // counted when it began
            else -> throttle?.notCounted()
        }
    }.onFailure { Log.w("SwksVault", "unlock attempt ledger not settled: ${it.javaClass.simpleName}") }
    return outcome
}

/** One boot-unlock attempt with [password], which this owns: [open] tries it, and on OPENED [keep] takes it. On
 * every other way out, a cancellation after the open included, [closeSeeds] runs and cannot be cancelled. */
internal suspend fun attemptUnlock(
    password: CharArray,
    open: suspend () -> UnlockOutcome,
    keep: (CharArray) -> Unit,
    closeSeeds: () -> Unit,
): UnlockOutcome {
    var kept = false
    try {
        return unlockAttempts.withLock {
            try {
                val outcome = open()
                if (outcome == UnlockOutcome.OPENED) {
                    kept = true
                    keep(password)
                }
                outcome
            } finally {
                if (!kept) withContext(NonCancellable + Dispatchers.Default) { closeSeeds() }
            }
        }
    } finally {
        if (!kept) password.fill('\u0000')
    }
}

private val unlockAttempts = Mutex()

/** Boot unlock: opens every hot wallet from [password] after one device prompt. It closes every open seed first,
 * because an already open wallet would answer without reading the password, and opening is the password check. */
internal suspend fun openVault(activity: FragmentActivity, password: CharArray, throttle: UnlockThrottle): UnlockOutcome {
    withContext(Dispatchers.Default) { ledgerGate({ throttle.remainingMs() }) }?.let { return it }
    withContext(Dispatchers.Default) { WalletSession.closeAll() }
    return openHotWallets(
        WalletStore.wallets.toList(),
        prompt = { promptOutcome(activity) },
        open = { id, checksPassword, auth ->
            openWalletSession(activity, id, password, throttle.takeIf { checksPassword }, auth)
        },
        close = { WalletSession.close(it) },
    )
}

/** Opens the hot [wallets] in order over one [prompt]: the first checks the password, the others open inside the
 * key's window. A cold wallet is never kept open: with no hot wallet the oldest is opened only to check the
 * password, then [close]d. */
internal suspend fun openHotWallets(
    wallets: List<DeviceWallet>,
    prompt: suspend () -> UnlockOutcome?,
    open: suspend (walletId: String, checksPassword: Boolean, auth: TimeBoundAuth) -> UnlockOutcome,
    close: (String) -> Unit,
): UnlockOutcome {
    val hot = wallets.filter { !it.cold }
    val check = hot.firstOrNull() ?: wallets.firstOrNull() ?: return UnlockOutcome.VAULT_UNAVAILABLE
    val window = BootWindow(prompt)
    val outcome = open(check.id, true, window)
    if (outcome != UnlockOutcome.OPENED) return outcome
    if (check.cold) {
        close(check.id)
        return outcome
    }
    hot.drop(1).forEach { open(it.id, false, window) }
    return outcome
}

/** The attempt ledger's word on an attempt, from [read] (the wait it still owes, or a throw): null when the
 * attempt may go on, THROTTLED while a wait is owed. Any other refusal is VAULT_UNAVAILABLE. [log] takes the
 * refusal's class name. */
internal fun ledgerGate(read: () -> Long, log: (String) -> Unit = { Log.w("SwksVault", it) }): UnlockOutcome? {
    val wait = try {
        read()
    } catch (e: Exception) {
        log("unlock attempt ledger refused: ${e.javaClass.simpleName}")
        return if (e is LedgerLockedException) UnlockOutcome.AUTH_CANCELLED else UnlockOutcome.VAULT_UNAVAILABLE
    }
    return if (wait > 0L) UnlockOutcome.THROTTLED else null
}
