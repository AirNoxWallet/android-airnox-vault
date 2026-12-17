package app.airnox.vault.device

import kotlin.coroutines.cancellation.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The fence a session's transport (BLE, QR) touches its driver through, so a lock that closes the driver under it
 * ends the touches instead of crashing that thread: skipped once retired, the closed handle's throw absorbed when
 * the close won the race, and every other throw, a cancellation included, still loud. */
class RetiredDriverFenceTest {

    @Test
    fun `before a retirement a touch runs and its value is answered`() {
        val fence = RetiredDriverFence()
        assertFalse(fence.isRetired)
        assertEquals(7, fence.call(0) { 7 })
    }

    @Test
    fun `before a retirement a closed handle's throw stays loud`() {
        val fence = RetiredDriverFence()
        val thrown = runCatching { fence.call(0) { throw IllegalStateException("session handle is not open") } }
        assertTrue(thrown.exceptionOrNull() is IllegalStateException)
    }

    @Test
    fun `after a retirement a touch is skipped and the stand-down value answered`() {
        val fence = RetiredDriverFence()
        fence.retire()
        var touched = false
        assertEquals(-1, fence.call(-1) { touched = true; 7 })
        assertFalse("a retired driver is never touched", touched)
    }

    @Test
    fun `a touch the lock's close overtook stands down instead of throwing`() {
        val fence = RetiredDriverFence()
        val answer = fence.call<Int?>(null) {
            // The lock retires, then closes, while this touch is already past the check.
            fence.retire()
            throw IllegalStateException("session handle is not open")
        }
        assertEquals(null, answer)
    }

    @Test
    fun `a retired fence lets any other throw through`() {
        val fence = RetiredDriverFence()
        val thrown = runCatching {
            fence.call(0) {
                fence.retire()
                throw IllegalArgumentException("not a lifecycle error")
            }
        }
        assertTrue(thrown.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun `a cancellation is never a stand-down, even past a retirement`() {
        val fence = RetiredDriverFence()
        val thrown = runCatching {
            fence.call(0) {
                fence.retire()
                throw CancellationException("the screen went away")
            }
        }
        assertTrue(thrown.exceptionOrNull() is CancellationException)
    }
}
