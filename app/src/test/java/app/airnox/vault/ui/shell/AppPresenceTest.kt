package app.airnox.vault.ui.shell

import app.airnox.vault.data.AutoLockPolicy
import app.airnox.vault.wallet.VaultSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the host reports about being in front, and the lock a request held while away reads from it. */
class AppPresenceTest {
    private val alarms = RecordingAlarm()
    private val host = AppPresence.platform
    private val effects = java.util.Collections.synchronizedList(mutableListOf<String>())

    // Records the lock's effects in order; [duringTeardown] runs inside the teardown with its guard.
    private inner class RecordingPlatform(val duringTeardown: (() -> Boolean) -> Unit = {}) : LockPlatform {
        override suspend fun teardown(live: () -> Boolean) {
            effects += "teardown"
            duringTeardown(live)
        }

        override fun closeVault(epoch: Long, done: () -> Unit) {
            effects += "close:$epoch"
            done()
        }

        override fun log(line: String) {
            effects += "log:$line"
        }
    }

    @Before
    fun install() {
        AppPresence.alarm = alarms
    }

    @After
    fun back() {
        AppPresence.onStart()
        AppPresence.autoLock = null
        AppPresence.alarm = null
        AppPresence.platform = host
        VaultSession.close()
    }

    @Test
    fun `leaving with the vault open starts the auto-lock clock, coming back stops it`() {
        AppPresence.autoLock = AutoLockPolicy.AFTER_1_MIN
        AppPresence.onStop(nowMs = 1_000L, vaultOpen = true)
        assertFalse(AppPresence.foreground)
        assertFalse(AppPresence.due(60_999L))
        assertTrue(AppPresence.due(61_000L))
        AppPresence.onStart()
        assertTrue(AppPresence.foreground)
        assertFalse("in front, nothing locks from here", AppPresence.due(1_000_000L))
    }

    @Test
    fun `leaving with the vault locked starts nothing`() {
        AppPresence.autoLock = AutoLockPolicy.IMMEDIATELY
        AppPresence.onStop(nowMs = 1_000L, vaultOpen = false)
        assertFalse(AppPresence.due(1_000_000L))
    }

    @Test
    fun `a listener hears each change until it stops listening`() {
        val heard = mutableListOf<Boolean>()
        val stop = AppPresence.listen { heard += it }
        AppPresence.onStop(1_000L, vaultOpen = true)
        AppPresence.onStart()
        stop()
        AppPresence.onStop(2_000L, vaultOpen = true)
        assertEquals(listOf(false, true), heard)
    }

    @Test
    fun `a lock step that throws does not keep the next from running`() = runBlocking {
        val ran = mutableListOf<String>()
        val failed = mutableListOf<String>()
        AppPresence.lockSteps(
            { failed += it.javaClass.simpleName },
            { ran += "link"; error("an unmapped code") },
            { ran += "coordinator"; throw IllegalArgumentException("no roster") },
            { ran += "journal" },
            live = { true },
        )
        assertEquals(listOf("link", "coordinator", "journal"), ran)
        assertEquals(
            "each failure reported by its class",
            listOf("IllegalStateException", "IllegalArgumentException"),
            failed,
        )
    }

    @Test
    fun `a lock whose caller is cancelled midway still runs every step to its end`() = runBlocking {
        val ran = mutableListOf<String>()
        lateinit var caller: Job
        caller = launch {
            AppPresence.lockSteps(
                {},
                { ran += "link"; caller.cancel() },
                { yield(); ran += "coordinator" },
                { withContext(Dispatchers.Default) { ran += "journal" } },
                live = { true },
            )
        }
        caller.join()
        assertEquals(listOf("link", "coordinator", "journal"), ran)
    }

    @Test
    fun `a stop with the vault open sets the deadline at the policy's time from the stop`() {
        AppPresence.autoLock = AutoLockPolicy.AFTER_1_MIN
        alarms.calls.clear()
        AppPresence.onStop(nowMs = 1_000L, vaultOpen = true)
        assertEquals(listOf("set:61000"), alarms.calls)
    }

    @Test
    fun `a stop with the vault locked cancels the deadline`() {
        AppPresence.autoLock = AutoLockPolicy.AFTER_1_MIN
        alarms.calls.clear()
        AppPresence.onStop(nowMs = 1_000L, vaultOpen = false)
        assertEquals(listOf("cancel"), alarms.calls)
    }

    @Test
    fun `a return cancels the deadline, so a person back in time is never locked in front`() {
        AppPresence.autoLock = AutoLockPolicy.AFTER_1_MIN
        AppPresence.onStop(nowMs = 1_000L, vaultOpen = true)
        alarms.calls.clear()
        AppPresence.onStart()
        assertEquals(listOf("cancel"), alarms.calls)
    }

    @Test
    fun `a policy that lands while away sets the deadline from the stop`() {
        AppPresence.onStop(nowMs = 1_000L, vaultOpen = true)
        alarms.calls.clear()
        AppPresence.autoLock = AutoLockPolicy.AFTER_5_MIN
        assertEquals(listOf("set:301000"), alarms.calls)
    }

    @Test
    fun `a policy that lands in front sets nothing`() {
        alarms.calls.clear()
        AppPresence.autoLock = AutoLockPolicy.AFTER_5_MIN
        assertEquals(emptyList<String>(), alarms.calls)
    }

    @Test
    fun `a second stop while away arms from its own time and is not heard again`() {
        AppPresence.autoLock = AutoLockPolicy.AFTER_1_MIN
        val heard = mutableListOf<Boolean>()
        val stop = AppPresence.listen { heard += it }
        AppPresence.onStop(nowMs = 1_000L, vaultOpen = false)
        alarms.calls.clear()
        AppPresence.onStop(nowMs = 5_000L, vaultOpen = true)
        stop()
        assertEquals(listOf(false), heard)
        assertEquals(listOf("set:65000"), alarms.calls)
        assertTrue(AppPresence.due(65_000L))
    }

    @Test
    fun `a deadline that finds the app in front locks nothing`() = runBlocking {
        AppPresence.autoLock = AutoLockPolicy.IMMEDIATELY
        val done = CompletableDeferred<Unit>()
        AppPresence.awayDeadline(Long.MAX_VALUE / 2) { done.complete(Unit) }
        withTimeout(5_000L) { done.await() }
    }

    @Test
    fun `a deadline that comes before the time is up locks nothing`() = runBlocking {
        AppPresence.autoLock = AutoLockPolicy.AFTER_1_MIN
        AppPresence.onStop(nowMs = 1_000L, vaultOpen = true)
        val done = CompletableDeferred<Unit>()
        AppPresence.awayDeadline(60_999L) { done.complete(Unit) }
        withTimeout(5_000L) { done.await() }
    }

    @Test
    fun `a deadline after the time is up logs, locks once, and then finishes`() = runBlocking {
        AppPresence.platform = RecordingPlatform()
        AppPresence.autoLock = AutoLockPolicy.AFTER_1_MIN
        AppPresence.onStop(nowMs = 1_000L, vaultOpen = true)
        val epoch = VaultSession.epoch
        val done = CompletableDeferred<Unit>()
        AppPresence.awayDeadline(61_000L) { effects += "done"; done.complete(Unit) }
        withTimeout(5_000L) { done.await() }
        assertEquals(
            listOf("log:the auto-lock time passed in the background: locking", "teardown", "close:$epoch", "done"),
            effects.toList(),
        )
    }

    @Test
    fun `a vault opened during the deadline's teardown stops it and keeps its own vault`() = runBlocking {
        val guard = mutableListOf<Boolean>()
        AppPresence.platform = RecordingPlatform { live ->
            guard += live()
            VaultSession.open("pw".toCharArray())
            guard += live()
        }
        AppPresence.autoLock = AutoLockPolicy.AFTER_1_MIN
        AppPresence.onStop(nowMs = 1_000L, vaultOpen = true)
        val armedFor = VaultSession.epoch
        val done = CompletableDeferred<Unit>()
        AppPresence.awayDeadline(61_000L) { done.complete(Unit) }
        withTimeout(5_000L) { done.await() }
        assertEquals("live before the open, not after", listOf(true, false), guard)
        assertTrue("the close is for the epoch the lock began in", "close:$armedFor" in effects)
        assertTrue(armedFor != VaultSession.epoch)
    }

    @Test
    fun `a lock's steps stop at the first one that finds the vault opened again`() = runBlocking {
        val ran = mutableListOf<String>()
        var sameVault = true
        AppPresence.lockSteps(
            {},
            { ran += "link" },
            { ran += "coordinator"; sameVault = false },
            { ran += "journal" },
            live = { sameVault },
        )
        assertEquals(listOf("link", "coordinator"), ran)
    }
}
