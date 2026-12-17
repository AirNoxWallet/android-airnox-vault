package app.airnox.vault.device

import java.util.concurrent.CopyOnWriteArraySet
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Process-scoped holder for the single [SapSessionManager] — the one live-link slot (a pairing OR a session) the
 * transports share, mirroring [DeviceCoordinatorHolder] for the coordinator it gates on. */
object SapSessionManagerHolder : SlotRelease {
    // Its sessions' entries go where the roster's do ([DeviceCoordinatorHolder.journal]): one process journal.
    val manager: SapSessionManager by lazy { SapSessionManager(DeviceCoordinatorHolder) { DeviceCoordinatorHolder.journal() } }

    /** A process-wide scope for releasing the slot when a screen goes away: the screen's own scope is cancelled
     * with it, and the slot would stay taken. */
    private val releaseScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val releaser = SlotReleaser(releaseScope, release = { owned -> manager.release(owned) })

    /** Frees the slot off the main thread, in a scope no screen's disposal can cancel, but only for the occupant
     * this caller owns. */
    override fun releaseAsync(owned: Any) = releaser.releaseAsync(owned)

    /** Frees the slot for an occupant that a teardown on the drive thread will name later ([owner]). Registered at
     * once, so the next link waits for this release instead of being refused as busy. */
    override fun releaseAsyncOnHandoff(owner: Deferred<Any?>) = releaser.releaseAsyncOnHandoff(owner)

    /** Waits for the releases still in flight, for a bounded time; call it before taking the slot for a new link.
     * After the bound the open is refused as busy instead of hanging. */
    override suspend fun awaitPendingRelease(boundMs: Long) {
        releaser.awaitPendingRelease(boundMs)
    }
}

/** The scoped-release launcher + in-flight ledger behind [SapSessionManagerHolder] — its own class, with the scope
 * and the release action injected, so the whole contract (the handoff of the owned object, the join, the bound,
 * the ledger pruning) is unit-testable off the singleton. */
internal class SlotReleaser(
    private val scope: CoroutineScope,
    private val awaitBoundMs: Long = AWAIT_BOUND_MS,
    private val handoffBoundMs: Long = HANDOFF_BOUND_MS,
    private val release: suspend (Any) -> Unit,
) {
    private val pending = CopyOnWriteArraySet<Job>()

    /** The releases not yet finished. A finished one leaves the list. */
    internal val inFlight: Int get() = pending.size

    /** Launch a release of [owned] and track it. A throwing release is contained (the scope must survive
     *  it) — the manager's scoped release treats a foreign object as a no-op, so a throw here is a real
     *  fault, but the ledger must still prune and later releases must still run. */
    fun releaseAsync(owned: Any) {
        val job = scope.launch { runCatching { release(owned) } }
        pending.add(job)
        // Fires immediately for an already-completed job, so the add above cannot leak it.
        job.invokeOnCompletion { pending.remove(job) }
    }

    /** Launches a release whose owner arrives later and tracks it from now. The bound is on the wait, never on the
     * release: dropping one would leave an occupant nobody closes. */
    fun releaseAsyncOnHandoff(owner: Deferred<Any?>) {
        // The release: unbounded, because a hand-off that arrives LATE must still free the slot.
        val releasing = scope.launch { runCatching { owner.await()?.let { release(it) } } }
        // The ledger entry: bounded, so a slow teardown costs the next caller its wait and no more.
        val tracked = scope.launch { withTimeoutOrNull(handoffBoundMs) { releasing.join() } }
        pending.add(tracked)
        tracked.invokeOnCompletion { pending.remove(tracked) }
    }

    /** Join every release in flight at entry, up to [awaitBoundMs]; jobs tracked later are the next caller's.
     * Returns true when everything landed, false on the liveness bound. */
    suspend fun awaitPendingRelease(boundMs: Long = awaitBoundMs): Boolean =
        withTimeoutOrNull(boundMs) {
            for (job in pending) job.join()
        } != null

    internal companion object {
        /** Generous next to a normal release (a native close, microseconds) yet small enough that a wedged
         *  one degrades into the open's named refusal rather than an eternal spinner. */
        const val AWAIT_BOUND_MS = 3_000L

        /** How long the LEDGER waits on a hand-off (see [releaseAsyncOnHandoff]) — long enough that a drive
         *  thread busy with an Argon2id unseal is still covered, short enough that a wedged one degrades into
         *  the next caller's named refusal. The release itself is never bounded. */
        const val HANDOFF_BOUND_MS = 10_000L
    }
}
