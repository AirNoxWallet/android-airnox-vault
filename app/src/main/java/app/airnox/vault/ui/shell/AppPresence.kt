package app.airnox.vault.ui.shell

import android.os.Handler
import android.os.Looper
import app.airnox.vault.data.AutoLockPolicy
import app.airnox.vault.device.DeviceCoordinatorHolder
import app.airnox.vault.device.SapSessionManagerHolder
import app.airnox.vault.diag.Log
import app.airnox.vault.journal.ActionJournals
import app.airnox.vault.ui.session.HeldRequestLock
import app.airnox.vault.wallet.VaultSession
import app.airnox.vault.wallet.WalletSession
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Whether the app is in front of the person, for what runs while it is not: a held request's notification, the
 * lock a request held after the auto-lock time takes ([HeldRequestLock]), and the auto-lock's deadline while away
 * ([AwayLock], delivered to [awayDeadline]). */
object AppPresence : HeldRequestLock {
    @Volatile
    var foreground: Boolean = true
        private set

    // When the app left the foreground with the vault open, on the monotonic clock; 0 while in front or locked.
    @Volatile
    private var backgroundedAtMs: Long = 0L

    private val listeners = CopyOnWriteArrayList<(Boolean) -> Unit>()
    private val lockScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Where the deadline while away is set; null sets none, and the policy is then applied only on return. */
    @Volatile
    internal var alarm: AwayAlarm? = null

    private val awayLock = AwayLock({ alarm }, ::lockNow)

    /** What a lock does through the platform: the host's own, or a JVM test's stand-in. */
    @Volatile
    internal var platform: LockPlatform = HostLockPlatform

    /** The auto-lock policy the host last read; null until the stored one has loaded. One that lands while away arms. */
    @Volatile
    var autoLock: AutoLockPolicy? = null
        set(value) {
            field = value
            // Set only while away with the vault open.
            val since = backgroundedAtMs
            if (since != 0L) awayLock.arm(value, since)
        }

    /** Hear every change of [foreground]; returns the call that stops it. */
    fun listen(listener: (Boolean) -> Unit): () -> Unit {
        listeners += listener
        return { listeners -= listener }
    }

    /** The host came to the front. */
    fun onStart() {
        foreground = true
        backgroundedAtMs = 0L
        awayLock.cancel()
        listeners.forEach { it(true) }
    }

    /** The host left the front at [nowMs]; [vaultOpen] says whether there is anything for the auto-lock to close. */
    fun onStop(nowMs: Long, vaultOpen: Boolean) {
        val wasInFront = foreground
        foreground = false
        backgroundedAtMs = if (vaultOpen) nowMs else 0L
        if (vaultOpen) awayLock.arm(autoLock, nowMs) else awayLock.cancel()
        if (wasInFront) listeners.forEach { it(false) }
    }

    override fun due(nowMs: Long): Boolean = lockDue(foreground, backgroundedAtMs, autoLock, nowMs)

    /** Lock now, off the caller's thread, in the host's order: [closeForLock], then the vault and the wallets'
     * seeds on the main thread, unless the vault was opened again meanwhile. */
    override fun lockNow() {
        lockScope.launch { lock {} }
    }

    /** The deadline while away came, at [nowMs] on the clock that counts deep sleep: lock as [lockNow] does when
     * the app is still away and the time has passed, read where the lock starts, and log that it ran. [done] runs
     * once it has finished, locked or not. */
    fun awayDeadline(nowMs: Long, done: () -> Unit) {
        lockScope.launch {
            if (!due(nowMs)) return@launch done()
            platform.log("the auto-lock time passed in the background: locking")
            lock(done)
        }
    }

    // The vault's open count is read first: an open that lands during the teardown is the person's, and neither the
    // steps still to run (its link, coordinator and journal key) nor the vault's close touch it.
    private suspend fun lock(done: () -> Unit) {
        val epoch = VaultSession.epoch
        platform.teardown { VaultSession.epoch == epoch }
        platform.closeVault(epoch, done)
    }

    /** The lock's teardown: the live link first, which flushes its answer, then the coordinator, then the
     * journal's key, so what the link's close recorded is written before the key is zeroed. Each step is contained
     * and runs only while [live] holds. */
    suspend fun closeForLock(live: () -> Boolean) = lockSteps(
        { Log.w(TAG, "a lock step failed: ${it.javaClass.simpleName}") },
        { SapSessionManagerHolder.manager.closeForLock() },
        { DeviceCoordinatorHolder.lock() },
        { ActionJournals.journal?.let { journal -> withContext(Dispatchers.IO) { journal.close() } } },
        live = live,
    )

    /** Runs [steps] in order, none cut short by a cancelled caller; a step's throw goes to [failed] and the next
     * runs. */
    internal suspend fun lockSteps(
        failed: (Throwable) -> Unit,
        vararg steps: suspend () -> Unit,
        live: () -> Boolean,
    ) = withContext(NonCancellable) {
        for (step in steps) {
            if (!live()) break
            runCatching { step() }.onFailure(failed)
        }
    }

    /** Whether a request held at [nowMs] finds the auto-lock time passed since the app left the front. */
    fun lockDue(foreground: Boolean, backgroundedAtMs: Long, policy: AutoLockPolicy?, nowMs: Long): Boolean =
        !foreground && backgroundedAtMs != 0L && policy != null && policy.shouldLock(nowMs - backgroundedAtMs)
}

private const val TAG = "AppPresence"

/** A lock's effects outside the app's own state. */
internal interface LockPlatform {
    /** Run [AppPresence.closeForLock]'s steps while [live] holds. */
    suspend fun teardown(live: () -> Boolean)

    /** On the main thread: close the vault and the wallets' seeds unless it opened after [epoch], then run [done]. */
    fun closeVault(epoch: Long, done: () -> Unit)

    fun log(line: String)
}

private object HostLockPlatform : LockPlatform {
    override suspend fun teardown(live: () -> Boolean) = AppPresence.closeForLock(live)

    override fun closeVault(epoch: Long, done: () -> Unit) {
        Handler(Looper.getMainLooper()).post {
            if (VaultSession.closeIf(epoch)) WalletSession.closeAll()
            done()
        }
    }

    override fun log(line: String) {
        Log.i(TAG, line)
    }
}

/** Sets and cancels the one deadline of the auto-lock while the app is away. */
internal interface AwayAlarm {
    /** Set the deadline at [atElapsedMs], on the clock that counts deep sleep, in place of the one before. */
    fun set(atElapsedMs: Long)

    fun cancel()
}

/** The auto-lock while the app is away: [arm] sets the deadline at the policy's time after [arm]'s `sinceMs`, runs
 * [lock] at once for a policy whose time is none, and cancels the deadline for one that never locks, as [cancel]
 * does (the app came back, or left locked). */
internal class AwayLock(private val alarm: () -> AwayAlarm?, private val lock: () -> Unit) {
    @Synchronized
    fun arm(policy: AutoLockPolicy?, sinceMs: Long) {
        when (val after = policy?.lockAfterMs) {
            null -> alarm()?.cancel()
            0L -> lock()
            else -> alarm()?.set(sinceMs + after)
        }
    }

    @Synchronized
    fun cancel() {
        alarm()?.cancel()
    }
}
