package app.airnox.vault.device

import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The launcher and ledger behind [SapSessionManagerHolder]: the next link is offered only after the previous
 * release landed. The wait is bounded, finished jobs are pruned, and a throwing release does not stop it. */
class SlotReleaserTest {

    @Test(timeout = 10_000)
    fun `releaseAsync hands the exact owned object to the release`() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            val seen = CopyOnWriteArrayList<Any>()
            val releaser = SlotReleaser(scope) { seen.add(it) }
            val owned = Any()
            releaser.releaseAsync(owned)
            releaser.awaitPendingRelease()
            assertEquals(1, seen.size)
            assertTrue("identity, not a copy or a substitute", seen[0] === owned)
        } finally {
            scope.cancel()
        }
    }

    @Test(timeout = 10_000)
    fun `awaitPendingRelease does not report done while a release is still running`() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            val gate = CompletableDeferred<Unit>()
            val releaser = SlotReleaser(scope) { gate.await() }
            releaser.releaseAsync(Any())

            val awaiter = scope.async { releaser.awaitPendingRelease() }
            delay(100) // give a broken (skipping) await every chance to return early
            assertFalse("the await must still be waiting on the live release", awaiter.isCompleted)

            gate.complete(Unit)
            assertTrue("and it reports DONE once the release lands", awaiter.await())
        } finally {
            scope.cancel()
        }
    }

    @Test(timeout = 10_000)
    fun `awaitPendingRelease joins every overlapping release, not only the newest`() = runBlocking {
        // Releases for different occupants can overlap across screens; the newest may be an instant no-op,
        // and reporting on it alone would claim "released" while an older close still runs.
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            val slowGate = CompletableDeferred<Unit>()
            val slow = Any()
            val releaser = SlotReleaser(scope) { owned -> if (owned === slow) slowGate.await() }
            releaser.releaseAsync(slow)
            releaser.releaseAsync(Any()) // the instant one

            val awaiter = scope.async { releaser.awaitPendingRelease() }
            delay(100)
            assertFalse("the SLOW release still gates the await", awaiter.isCompleted)

            slowGate.complete(Unit)
            assertTrue(awaiter.await())
        } finally {
            scope.cancel()
        }
    }

    @Test(timeout = 10_000)
    fun `the await is BOUNDED - a wedged release degrades to false instead of hanging`() = runBlocking {
        // A release that never lands must end in a named refusal, not in an endless wait.
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            val never = CompletableDeferred<Unit>()
            val releaser = SlotReleaser(scope, awaitBoundMs = 200) { never.await() }
            releaser.releaseAsync(Any())
            assertFalse("the bound fires and reports NOT done", releaser.awaitPendingRelease())
        } finally {
            scope.cancel()
        }
    }

    @Test(timeout = 10_000)
    fun `a throwing release is contained, pruned, and does not poison later releases`() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            val seen = CopyOnWriteArrayList<Any>()
            val releaser = SlotReleaser(scope) { owned ->
                if (owned is String) throw IllegalStateException("simulated release fault")
                seen.add(owned)
            }
            releaser.releaseAsync("throws")
            assertTrue("the await still completes over the failed release", releaser.awaitPendingRelease())

            val owned = Any()
            releaser.releaseAsync(owned)
            assertTrue(releaser.awaitPendingRelease())
            assertTrue("the scope survived the throw and served the next release", seen[0] === owned)
        } finally {
            scope.cancel()
        }
    }

    @Test(timeout = 10_000)
    fun `a hand-off release is in the ledger BEFORE its owner is known`() = runBlocking {
        // The ledger covers a hand-off release from the moment the screen goes away, not from the moment the drive
        // thread gets to it: the next link is offered at once.
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            val seen = CopyOnWriteArrayList<Any>()
            val releaser = SlotReleaser(scope) { seen.add(it) }
            val handoff = CompletableDeferred<Any?>()
            releaser.releaseAsyncOnHandoff(handoff)

            val awaiter = scope.async { releaser.awaitPendingRelease() }
            delay(100)
            assertFalse("the await covers a release whose owner has not arrived yet", awaiter.isCompleted)
            assertEquals(1, releaser.inFlight)

            val owned = Any()
            handoff.complete(owned)
            assertTrue(awaiter.await())
            assertEquals(1, seen.size)
            assertTrue("the object handed over is the one released", seen[0] === owned)
        } finally {
            scope.cancel()
        }
    }

    @Test(timeout = 10_000)
    fun `a hand-off of nothing releases nothing`() = runBlocking {
        // The teardown found no occupant: nothing ever connected, or the central-gone path already released
        // it. The unscoped alternative — release "whatever is there" — is the defect the scoped form exists
        // to close, so a null must stay a no-op rather than degrade into it.
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            val seen = CopyOnWriteArrayList<Any>()
            val releaser = SlotReleaser(scope) { seen.add(it) }
            releaser.releaseAsyncOnHandoff(CompletableDeferred<Any?>().apply { complete(null) })
            assertTrue(releaser.awaitPendingRelease())
            assertTrue("nothing was released", seen.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test(timeout = 10_000)
    fun `a LATE hand-off is still released, though the ledger stops waiting for it`() = runBlocking {
        // THE BOUND IS ON THE LEDGER ENTRY, NEVER ON THE RELEASE.
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            val seen = CopyOnWriteArrayList<Any>()
            val releaser = SlotReleaser(scope, handoffBoundMs = 150) { seen.add(it) }
            val handoff = CompletableDeferred<Any?>()
            releaser.releaseAsyncOnHandoff(handoff)

            var spins = 0
            while (releaser.inFlight != 0 && spins++ < 200) delay(10)
            assertEquals("the ledger gives up, so the next caller is not blocked forever", 0, releaser.inFlight)
            assertTrue("nothing is released while the promise is still open", seen.isEmpty())

            val owned = Any()
            handoff.complete(owned)
            spins = 0
            while (seen.isEmpty() && spins++ < 200) delay(10)
            assertEquals("the late hand-off is honoured, not discarded", 1, seen.size)
            assertTrue(seen[0] === owned)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `the ledger waits longer on a hand-off than a caller waits on the ledger`() {
        // Their ORDER is the contract: a slow-but-live teardown must still be covered by the ledger after
        // the next caller's own wait has degraded into its named BUSY refusal. Swap them and a routine slow
        // teardown stops being covered at all.
        assertTrue(
            "HANDOFF_BOUND_MS must exceed AWAIT_BOUND_MS",
            SlotReleaser.HANDOFF_BOUND_MS > SlotReleaser.AWAIT_BOUND_MS,
        )
    }

    @Test(timeout = 10_000)
    fun `completed releases leave the ledger`() = runBlocking {
        // Without the prune, finished jobs would pile up for the process's life.
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            val releaser = SlotReleaser(scope) { }
            releaser.releaseAsync(Any())
            releaser.releaseAsync(Any())
            releaser.awaitPendingRelease()
            // invokeOnCompletion runs after join() resumes us; give it its dispatch.
            var spins = 0
            while (releaser.inFlight != 0 && spins++ < 100) delay(10)
            assertEquals("the ledger is empty once every release landed", 0, releaser.inFlight)
        } finally {
            scope.cancel()
        }
    }
}
