package app.airnox.vault.device

import app.airnox.vault.crypto.HardwareEnvelopeLockedException
import app.airnox.vault.crypto.SapStaticRepository
import app.airnox.vault.transport.NativePeerStore
import app.airnox.vault.transport.SapPeerStoreRepository
import app.airnox.vault.transport.SapPairingSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Pure-JVM coverage of the process-scoped [DeviceCoordinatorHolder]: FIRST-WINS attach (a second coordinator is
 * ignored, so the bootstrapped identity survives Activity recreation), delegation of [bootstrap] to the attached
 * coordinator, and the observable fingerprint reflecting the coordinator's state. */
class DeviceCoordinatorHolderTest {

    private class FakeSapStaticRepo(private val onLoad: () -> ByteArray) : SapStaticRepository {
        override fun loadOrCreate(password: CharArray): ByteArray = onLoad()
        override fun quarantineIfCorrupt(password: CharArray, beforeArchive: () -> Unit): Boolean {
            beforeArchive()
            return true
        }
        override fun wipe() {}

        // These JVM tests never open a real endpoint (that needs the .so), so the identity seam is deliberately
        // unimplemented rather than faked — a fake frame would let a test pretend a pairing opened on an identity
        // that does not exist.
        override fun <T> withSealedFrame(block: (ByteArray) -> T): T =
            throw UnsupportedOperationException("no sealed frame in this JVM fake")
    }

    private val remintLine = "AirGap identity re-minted over a corrupt one: every pairing was dropped"

    // A corrupt identity on the first load: the quarantine archives it and the second load mints [then].
    private fun corruptThenMinted(then: () -> Unit = {}): FakeSapStaticRepo {
        var loads = 0
        return FakeSapStaticRepo {
            if (++loads == 1) throw RuntimeException("corrupt") else ByteArray(32).also { then() }
        }
    }

    @Before
    fun detach() = DeviceCoordinatorHolder.detachForTest()

    private class FakePeerStoreRepo : SapPeerStoreRepository {
        override fun load(): NativePeerStore? = null
        override fun save(store: NativePeerStore) {}
        override fun saveEmpty() {}
        override fun quarantineIfCorrupt(): Boolean = true
    }

    @Test
    fun `first-wins attach delegates bootstrap and reflects the coordinator state`() = runBlocking {
        var firstReached = false
        var secondReached = false
        val first = FakeSapStaticRepo { firstReached = true; throw HardwareEnvelopeLockedException("locked") }
        val second = FakeSapStaticRepo { secondReached = true; throw HardwareEnvelopeLockedException("locked") }

        val firstLog = mutableListOf<String>()
        val secondLog = mutableListOf<String>()
        DeviceCoordinatorHolder.attach(DeviceCoordinator(first, FakePeerStoreRepo())) { firstLog += it }
        DeviceCoordinatorHolder.attach(DeviceCoordinator(second, FakePeerStoreRepo())) { secondLog += it } // ignored

        DeviceCoordinatorHolder.bootstrap("pw".toCharArray()) // must not throw

        assertTrue("bootstrap reached the FIRST-attached coordinator", firstReached)
        assertFalse("a second attach is ignored (first-wins)", secondReached)
        // The locked bootstrap is logged by the first attach's log: the reason, the document and the class name,
        // never the exception's message.
        assertEquals(
            listOf("AirGap bootstrap did not activate: AirGap bootstrap locked, retry after unlock (identity): " +
                "HardwareEnvelopeLockedException"),
            firstLog,
        )
        assertTrue(secondLog.isEmpty())
        // The identity aborted (locked) -> un-activated -> the observable fingerprint is null.
        assertNull(DeviceCoordinatorHolder.identityFingerprint)
        assertFalse(DeviceCoordinatorHolder.isReady())

        DeviceCoordinatorHolder.lock() // must not throw
        assertNull(DeviceCoordinatorHolder.identityFingerprint)
    }

    @Test
    fun `a re-minted identity is logged`() = runBlocking {
        val log = mutableListOf<String>()
        DeviceCoordinatorHolder.attach(DeviceCoordinator(corruptThenMinted(), FakePeerStoreRepo())) { log += it }

        DeviceCoordinatorHolder.bootstrap("pw".toCharArray())

        assertTrue("the re-mint is logged: $log", remintLine in log)
    }

    @Test
    fun `a re-mint a lock cancels is still logged`() = runBlocking {
        val log = mutableListOf<String>()
        lateinit var bootstrap: Job
        val id = corruptThenMinted { bootstrap.cancel() } // the lock lands while the identity is re-minted
        DeviceCoordinatorHolder.attach(DeviceCoordinator(id, FakePeerStoreRepo())) { log += it }

        bootstrap = launch { DeviceCoordinatorHolder.bootstrap("pw".toCharArray()) }
        bootstrap.join()

        assertTrue("the bootstrap was cancelled", bootstrap.isCancelled)
        assertTrue("the re-mint is logged: $log", remintLine in log)
    }

    // A write cancelled while it waits for the mutex, which a bootstrap holds: what the write ended with.
    private fun cancelledWhileWaiting(write: suspend () -> Unit): Throwable? = runBlocking {
        val loading = CountDownLatch(1)
        val release = CountDownLatch(1)
        val id = FakeSapStaticRepo {
            loading.countDown()
            release.await(10, TimeUnit.SECONDS)
            throw HardwareEnvelopeLockedException("locked")
        }
        DeviceCoordinatorHolder.attach(DeviceCoordinator(id, FakePeerStoreRepo())) {}
        val holding = launch(Dispatchers.Default) { DeviceCoordinatorHolder.bootstrap("pw".toCharArray()) }
        assertTrue("the bootstrap holds the mutex", loading.await(10, TimeUnit.SECONDS))

        var ended: Throwable? = null
        val waiting = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                write()
            } catch (t: Throwable) {
                ended = t
            }
        }
        waiting.cancel() // the screen that started it leaves while the mutex is still held
        release.countDown()
        holding.join()
        waiting.join()
        ended
    }

    private fun assertReachedTheRoster(what: String, ended: Throwable?) {
        assertFalse("$what unwound as a cancellation: $ended", ended is CancellationException)
        assertTrue("$what reached the roster: $ended", ended?.message.orEmpty().contains("not bootstrapped"))
    }

    @Test
    fun `a pairing record cancelled while it waits for the mutex still reaches the roster`() {
        val ended = cancelledWhileWaiting {
            DeviceCoordinatorHolder.recordPairedPeer(ByteArray(32) { 1 }, "desk", SapPairingSession.Transport.QR)
        }
        assertReachedTheRoster("the record", ended)
    }

    @Test
    fun `a desktop's unbind cancelled while it waits still reaches the roster`() {
        val ended = cancelledWhileWaiting { DeviceCoordinatorHolder.unbindWallet(ByteArray(32) { 1 }, "w") }
        assertReachedTheRoster("the unbind", ended)
    }

    @Test
    fun `a wallet's grant drop cancelled while it waits still reaches the roster`() {
        val ended = cancelledWhileWaiting { DeviceCoordinatorHolder.dropWalletGrants("w") }
        assertReachedTheRoster("the grant drop", ended)
    }

    @Test
    fun `a grant edit cancelled while it waits still reaches the roster`() {
        val ended = cancelledWhileWaiting {
            DeviceCoordinatorHolder.changeGrant(ByteArray(32) { 1 }, GrantChange(share = setOf("w")))
        }
        assertReachedTheRoster("the grant edit", ended)
    }

    @Test
    fun `a pro consent cancelled while it waits still reaches the roster`() {
        val ended = cancelledWhileWaiting { DeviceCoordinatorHolder.setProAllowed(ByteArray(32) { 1 }, true) }
        assertReachedTheRoster("the pro consent", ended)
    }

    @Test
    fun `a forget cancelled while it waits still reaches the roster`() {
        val ended = cancelledWhileWaiting { DeviceCoordinatorHolder.forgetPeer(ByteArray(32) { 1 }) }
        assertReachedTheRoster("the forget", ended)
    }
}
