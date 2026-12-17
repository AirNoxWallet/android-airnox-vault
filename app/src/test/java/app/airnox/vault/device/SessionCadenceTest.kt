package app.airnox.vault.device

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** The two session cadences, pinned because they are TUNING VALUES with no other guard. */
class SessionCadenceTest {

    @Test
    fun `an animated qr frame is shown for 300 ms`() {
        assertEquals(300L, SessionParams.QR_TICK_MS)
    }

    @Test
    fun `the radio cadence is untouched by the frame time`() {
        assertEquals(200L, SessionParams.TICK_MS)
    }

    @Test
    fun `the frame time and the radio cadence are separate values`() {
        assertNotEquals(SessionParams.TICK_MS, SessionParams.QR_TICK_MS)
    }
}
