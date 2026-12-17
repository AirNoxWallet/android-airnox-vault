package app.airnox.vault.data

import app.airnox.vault.device.SessionParams
import org.junit.Assert.assertEquals
import org.junit.Test

/** The frame time's range and default. The default is [SessionParams.QR_TICK_MS]. */
class QrFrameTimeTest {

    @Test
    fun `the default is the session's frame time`() {
        assertEquals(SessionParams.QR_TICK_MS, QrFrameTime.DEFAULT_MS)
        assertEquals(300L, QrFrameTime.DEFAULT_MS)
    }

    @Test
    fun `the range and the step of the slider`() {
        assertEquals(100L, QrFrameTime.MIN_MS)
        assertEquals(2_000L, QrFrameTime.MAX_MS)
        assertEquals(50L, QrFrameTime.STEP_MS)
    }

    @Test
    fun `the clamp moves a value outside the range to its nearer end and leaves the inside alone`() {
        assertEquals(100L, QrFrameTime.clamp(0L)) // 0 would erase the dwell
        assertEquals(100L, QrFrameTime.clamp(-40L))
        assertEquals(100L, QrFrameTime.clamp(99L))
        assertEquals(100L, QrFrameTime.clamp(100L))
        assertEquals(333L, QrFrameTime.clamp(333L))
        assertEquals(2_000L, QrFrameTime.clamp(2_000L))
        assertEquals(2_000L, QrFrameTime.clamp(2_001L))
        assertEquals(2_000L, QrFrameTime.clamp(Long.MAX_VALUE))
    }

    @Test
    fun `the snap moves a value to the nearest step inside the range`() {
        assertEquals(500L, QrFrameTime.snap(512L))
        assertEquals(500L, QrFrameTime.snap(524L))
        assertEquals(550L, QrFrameTime.snap(525L)) // a half step goes up
        assertEquals(300L, QrFrameTime.snap(300L))
        assertEquals(100L, QrFrameTime.snap(0L))
        assertEquals(100L, QrFrameTime.snap(124L))
        assertEquals(2_000L, QrFrameTime.snap(1_990L))
        assertEquals(2_000L, QrFrameTime.snap(Long.MAX_VALUE))
    }

    @Test
    fun `a stored value is read clamped, and an absent one is the default`() {
        assertEquals(QrFrameTime.DEFAULT_MS, QrFrameTime.fromStored(null))
        assertEquals(750L, QrFrameTime.fromStored(750L))
        assertEquals(100L, QrFrameTime.fromStored(0L))
        assertEquals(2_000L, QrFrameTime.fromStored(50_000L))
    }
}
