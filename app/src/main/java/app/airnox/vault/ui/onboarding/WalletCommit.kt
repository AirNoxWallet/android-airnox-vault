package app.airnox.vault.ui.onboarding

import app.airnox.vault.crypto.KdfMemoryException
import app.airnox.vault.diag.Log
import app.airnox.vault.wallet.BiometricAuthException
import app.airnox.vault.wallet.VaultSession
import app.airnox.vault.wallet.isUserCancel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** What a commit ended in, for the flow to show. A cancelled commit ends in none: it throws. */
internal sealed interface CommitOutcome {
    /** Stored, the password handed over and the session opened or left to the next unlock. */
    data object Committed : CommitOutcome

    /** The device holds a wallet with this id: nothing was stored. */
    data object Duplicate : CommitOutcome

    /** The person dismissed the prompt: nothing was stored, and the flow stays on its terminal step. */
    data object Dismissed : CommitOutcome

    /** Nothing was stored; [memory]: Argon2id could not get its memory. */
    data class Failed(val memory: Boolean) : CommitOutcome
}

/** The commit's steps that reach native code, the keystore, the prompt or the store; [NativeCommitDevice] on a phone. */
interface CommitDevice {
    /** The `wi:` the draft's seed derives to; throws on a seed it cannot read. Public material only crosses. */
    suspend fun walletId(draft: OnboardingDraft): String

    /** Whether the device holds a wallet with [walletId]. */
    fun holds(walletId: String): Boolean

    /** The draft's seed sealed under [password]: the inner frame. Throws [KdfMemoryException] without memory. */
    suspend fun seal(password: CharArray, draft: OnboardingDraft): ByteArray

    /** Wraps [frame] inside the person's authentication and stores the wallet; throws [BiometricAuthException]. */
    suspend fun store(walletId: String, draft: OnboardingDraft, frame: ByteArray)

    /** Opens the stored wallet's session from [frame]. */
    suspend fun openSession(walletId: String, password: CharArray, frame: ByteArray)
}

/** The onboarding's commit: derives the wallet id, refuses one the device holds, seals the seed and stores the
 * record. Nothing is stored after a cancellation. The password is wiped unless the vault session takes it over. */
internal suspend fun commitWallet(
    draft: OnboardingDraft,
    device: CommitDevice,
    // android.util.Log is a stub that throws under the JVM tests, which pass their own.
    log: (String) -> Unit = { Log.w(TAG, it) },
): CommitOutcome {
    val owned = draft.password.takeIf { typed -> typed.any { !it.isWhitespace() } }?.copyOf()
    var handedOver = false
    var frame: ByteArray? = null
    var spent = false
    try {
        val password = owned ?: VaultSession.appPassword ?: CharArray(0)
        require(password.isNotEmpty()) { "vault password unavailable at commit" }
        // Derived first: cheap beside the seal, it fails fast and gates the duplicate check. A derivation fault is
        // not a seal fault.
        val walletId = try {
            device.walletId(draft)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("could not derive wallet id: ${e.javaClass.simpleName}: ${e.message}")
            return CommitOutcome.Failed(memory = false)
        }
        // `wi:` is deterministic, so a re-import is the wallet held, not a second one: said, never overwritten.
        if (device.holds(walletId)) return CommitOutcome.Duplicate
        val sealed = device.seal(password, draft)
        frame = sealed
        currentCoroutineContext().ensureActive()
        device.store(walletId, draft, sealed)
        if (owned != null) {
            VaultSession.open(owned)
            handedOver = true
        }
        // A relock that races this open is refused inside WalletSession.open; a cold wallet stays sealed until its
        // own Unlock.
        try {
            openUnlessCold(draft.cold) { device.openSession(walletId, password, sealed) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            log("post-seal session open failed (wallet persisted; re-opens next unlock): ${e.javaClass.simpleName}")
        }
        spent = true
        return CommitOutcome.Committed
    } catch (e: CancellationException) {
        spent = true
        throw e
    } catch (e: BiometricAuthException) {
        // A dismissal returns to the terminal step; a fault (a lockout, no enrolled biometric) is said. Nothing was
        // stored either way: the store runs after the prompt.
        log("wallet seal auth failed: ${e.code}")
        return if (isUserCancel(e.code)) CommitOutcome.Dismissed else CommitOutcome.Failed(memory = false)
    } catch (e: KdfMemoryException) {
        log("could not seal wallet: no memory for Argon2id")
        return CommitOutcome.Failed(memory = true)
    } catch (e: Exception) {
        // The seal or the wrap failed (the keystore unavailable, the screen lock removed): the store runs after the
        // wrap, so nothing was stored, and the person may retry.
        log("could not seal wallet: ${e.javaClass.simpleName}: ${e.message}")
        return CommitOutcome.Failed(memory = false)
    } finally {
        frame?.fill(0)
        if (spent) draft.wipeSecrets()
        if (!handedOver) owned?.fill('\u0000')
    }
}

/** Runs [open], the session open after a seal, unless the wallet was added [cold]. */
internal suspend fun openUnlessCold(cold: Boolean, open: suspend () -> Unit) {
    if (!cold) open()
}

private const val TAG = "SwksVault"
