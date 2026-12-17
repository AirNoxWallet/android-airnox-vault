package app.airnox.vault.device

import kotlinx.coroutines.Deferred

/** The single slot's RELEASE seam — the three calls a transport flow makes about the slot it holds, without
 * reaching for the process-scoped [SapSessionManagerHolder] directly. */
interface SlotRelease {

    /** Free the slot, off the caller's thread, but ONLY if [owned] is the exact occupant this caller put
     *  there. Anything else is a no-op — a release queued from a flow that already lost the slot must never
     *  tear down its successor. */
    fun releaseAsync(owned: Any)

    /** The same, for an occupant that is only IDENTIFIED LATER — see
     *  [SapSessionManagerHolder.releaseAsyncOnHandoff]. Tracked from NOW, so a caller awaiting the pending
     *  releases covers this one even though the object it will free has not arrived. */
    fun releaseAsyncOnHandoff(owner: Deferred<Any?>)

    /** Waits for the releases still in flight, for a bounded time. A caller on the drive thread passes a short
     * bound, because the release may itself be waiting for that thread. */
    suspend fun awaitPendingRelease(boundMs: Long = SlotReleaser.AWAIT_BOUND_MS)

    companion object {
        /** The bound a caller ON the drive thread passes — see [awaitPendingRelease]. */
        const val DRIVE_THREAD_WAIT_MS: Long = 250L
    }
}
