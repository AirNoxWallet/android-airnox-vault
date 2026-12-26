package app.airnox.vault.device

import app.airnox.vault.crypto.HardwareEnvelopeLockedException
import app.airnox.vault.crypto.SapStaticRepository
import app.airnox.vault.transport.NativePeerStore
import app.airnox.vault.transport.SapPeerStoreRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** The coordinator's recovery, without native code: a locked document aborts and is never archived, a corrupt one
 * is quarantined and bootstrapped again once, and onUnlock never throws. */
class DeviceCoordinatorTest {

    private val somePublic = ByteArray(32) { it.toByte() }

    /** A sap-static repo whose loadOrCreate behaviour is a per-call script; records quarantine calls, and its
     *  quarantine reports [archives] (true: the document was corrupt and is set aside; false: it is healthy). */
    private class FakeSapStaticRepo(
        private val archives: Boolean = true,
        private val events: MutableList<String> = mutableListOf(),
        private val loadOrCreate: () -> ByteArray,
    ) : SapStaticRepository {
        var quarantineCalls = 0
        override fun loadOrCreate(password: CharArray): ByteArray = loadOrCreate.invoke()

        // As the disk repository does it: a corrupt document runs the caller's step, then is archived.
        override fun quarantineIfCorrupt(password: CharArray, beforeArchive: () -> Unit): Boolean {
            quarantineCalls++
            if (!archives) return false
            beforeArchive()
            events += "identity archived"
            return true
        }
        override fun wipe() {}

        // These JVM tests never open a real endpoint (that needs the .so), so the identity seam is deliberately
        // unimplemented rather than faked — a fake frame would let a test pretend a pairing opened on an identity
        // that does not exist.
        override fun <T> withSealedFrame(block: (ByteArray) -> T): T =
            throw UnsupportedOperationException("no sealed frame in this JVM fake")
    }

    /** A peer-store repo whose load behaviour is a per-call script; records loads, saves and quarantine calls. */
    private class FakePeerStoreRepo(
        private val events: MutableList<String> = mutableListOf(),
        private val load: () -> NativePeerStore?,
    ) : SapPeerStoreRepository {
        var quarantineCalls = 0
        var loads = 0
        var saves = 0
        var emptied = 0
        var failEmptying = false
        override fun load(): NativePeerStore? { loads++; return load.invoke() }
        override fun save(store: NativePeerStore) { saves++ }

        override fun saveEmpty() {
            if (failEmptying) throw IOException("the roster cannot be written")
            emptied++
            events += "roster emptied"
        }
        override fun quarantineIfCorrupt(): Boolean { quarantineCalls++; return true }
    }

    @Test
    fun `a locked identity aborts un-activated and never archives`() {
        val id = FakeSapStaticRepo { throw HardwareEnvelopeLockedException("locked") }
        val roster = FakePeerStoreRepo { throw AssertionError("roster must not be reached when the identity is locked") }
        val coord = DeviceCoordinator(id, roster)

        coord.onUnlock("pw".toCharArray()) // must not throw

        assertFalse(coord.identityReady())
        assertThrows(IllegalStateException::class.java) { coord.pairedPeers() } // unreadable, not empty
        assertTrue(coord.lastError().isNotEmpty())
        assertEquals("a locked KEK is NEVER archived", 0, id.quarantineCalls)
    }

    @Test
    fun `a locked roster aborts un-activated and never archives`() {
        val id = FakeSapStaticRepo { somePublic }
        val roster = FakePeerStoreRepo { throw HardwareEnvelopeLockedException("locked") }
        val coord = DeviceCoordinator(id, roster)

        coord.onUnlock("pw".toCharArray())

        assertFalse(coord.identityReady())
        assertTrue(coord.lastError().isNotEmpty())
        assertEquals(0, roster.quarantineCalls)
    }

    @Test
    fun `a corrupt identity is quarantined and re-minted once`() {
        var idCall = 0
        val id = FakeSapStaticRepo { if (++idCall == 1) throw RuntimeException("corrupt") else somePublic }
        // Abort at the roster (locked) after the identity recovers, so the success path never reaches native.
        val roster = FakePeerStoreRepo { throw HardwareEnvelopeLockedException("locked") }
        val coord = DeviceCoordinator(id, roster)

        coord.onUnlock("pw".toCharArray())

        assertEquals("the corrupt identity was quarantined once", 1, id.quarantineCalls)
        assertEquals("loadOrCreate was retried after quarantine", 2, idCall)
        assertTrue("the retry minted a fresh identity", coord.identityReminted())
        assertEquals("a re-mint invalidates the roster rather than loading it", 0, roster.loads)
        assertEquals("the empty roster was persisted once", 1, roster.emptied)
        assertFalse(coord.identityReady()) // still aborted (no native roster in a JVM test)
    }

    @Test
    fun `a re-mint empties the stored roster before the corrupt identity is archived`() {
        val events = mutableListOf<String>()
        var idCall = 0
        val id = FakeSapStaticRepo(events = events) {
            if (++idCall == 1) throw RuntimeException("corrupt") else somePublic.also { events += "identity minted" }
        }
        val roster = FakePeerStoreRepo(events) { throw AssertionError("a re-mint loads no roster") }

        DeviceCoordinator(id, roster).onUnlock("pw".toCharArray())

        assertEquals(listOf("roster emptied", "identity archived", "identity minted"), events)
    }

    @Test
    fun `a roster that cannot be emptied leaves the corrupt identity in place for the next unlock`() {
        val events = mutableListOf<String>()
        var idCall = 0
        // Corrupt for as long as nothing archived it; a load after the archive mints.
        val id = FakeSapStaticRepo(events = events) {
            idCall++
            if ("identity archived" !in events) throw RuntimeException("corrupt")
            somePublic.also { events += "identity minted" }
        }
        val roster = FakePeerStoreRepo(events) { throw AssertionError("the old roster must never be loaded") }
        roster.failEmptying = true
        val coord = DeviceCoordinator(id, roster)

        coord.onUnlock("pw".toCharArray()) // must not throw

        assertTrue("nothing was archived or minted: $events", events.isEmpty())
        assertEquals("the identity was not asked for again", 1, idCall)
        assertFalse(coord.identityReminted())
        assertFalse(coord.identityReady())
        assertTrue(coord.lastError().isNotEmpty())

        roster.failEmptying = false
        coord.onUnlock("pw".toCharArray())

        assertEquals(listOf("roster emptied", "identity archived", "identity minted"), events)
        assertTrue(coord.identityReminted())
        assertEquals("the old roster was never read", 0, roster.loads)
    }

    @Test
    fun `a transient identity failure with nothing archived re-mints nothing and leaves the roster alone`() {
        var idCall = 0
        val id = FakeSapStaticRepo(archives = false) {
            if (++idCall == 1) throw IOException("transient") else somePublic
        }
        val roster = FakePeerStoreRepo { null }
        val coord = DeviceCoordinator(id, roster)

        coord.onUnlock("pw".toCharArray()) // must not throw

        assertEquals("the quarantine was asked once", 1, id.quarantineCalls)
        assertEquals("a healthy identity is not loaded again", 1, idCall)
        assertFalse("nothing was minted", coord.identityReminted())
        assertEquals("the stored roster is neither read nor replaced", 0 to 0, roster.loads to roster.saves)
        assertFalse(coord.identityReady())
        assertTrue(coord.lastError().isNotEmpty())
    }

    @Test
    fun `a corrupt roster is quarantined and reloaded`() {
        val id = FakeSapStaticRepo { somePublic }
        var rosterCall = 0
        // 1st load: corrupt (throw). After quarantine, 2nd load: locked -> abort (so native open is never hit).
        val roster = FakePeerStoreRepo {
            if (++rosterCall == 1) throw RuntimeException("corrupt") else throw HardwareEnvelopeLockedException("locked")
        }
        val coord = DeviceCoordinator(id, roster)

        coord.onUnlock("pw".toCharArray())

        assertEquals("the corrupt roster was quarantined once", 1, roster.quarantineCalls)
        assertEquals("load was retried after quarantine", 2, rosterCall)
        assertFalse(coord.identityReady())
    }

    @Test
    fun `an unrecoverable identity failure leaves it un-activated without throwing`() {
        // Corrupt, quarantine, retry ALSO throws (unrecoverable) -> un-activated, never throws.
        val id = FakeSapStaticRepo { throw RuntimeException("persistently broken") }
        val roster = FakePeerStoreRepo { throw AssertionError("roster must not be reached") }
        val coord = DeviceCoordinator(id, roster)

        coord.onUnlock("pw".toCharArray()) // must not throw despite the retry also failing

        assertFalse(coord.identityReady())
        assertTrue(coord.lastError().isNotEmpty())
        assertEquals(1, id.quarantineCalls)
    }

    @Test
    fun `onLock after an aborted unlock clears the error and stays un-activated`() {
        val id = FakeSapStaticRepo { throw HardwareEnvelopeLockedException("locked") }
        val roster = FakePeerStoreRepo { null }
        val coord = DeviceCoordinator(id, roster)
        coord.onUnlock("pw".toCharArray())
        assertTrue("the aborted unlock recorded a reason", coord.lastError().isNotEmpty())

        coord.onLock() // must not throw

        assertFalse(coord.identityReady())
        assertThrows(IllegalStateException::class.java) { coord.pairedPeers() } // unreadable, not empty
        assertTrue("onLock returns to a clean idle state (no stale error)", coord.lastError().isEmpty())
    }
}
