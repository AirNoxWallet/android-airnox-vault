package app.airnox.vault.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The two decisions the drawn views make in plain arithmetic: where a QR bitmap lands and at what whole scale
 * ([qrPlacement]), and whether a released row settles open ([settlesOpen]). */
class DrawnViewRulesTest {

    @Test
    fun `a symbol takes the largest whole scale that fits both axes, centred`() {
        // 33 modules in 400 x 300: 300 / 33 = 9, so 297 px, centred on both axes.
        assertEquals(Blit(left = 51, top = 1, scale = 9), qrPlacement(400, 300, 33, 33))
        assertEquals(Blit(left = 0, top = 0, scale = 10), qrPlacement(330, 330, 33, 33))
        // One pixel short of the next whole scale stays at the lower one.
        assertEquals(9, qrPlacement(329, 329, 33, 33).scale)
    }

    @Test
    fun `an area smaller than the symbol keeps one pixel per module, from its corner`() {
        assertEquals(Blit(left = 0, top = 0, scale = 1), qrPlacement(20, 20, 33, 33))
        assertEquals(Blit(left = 0, top = 3, scale = 1), qrPlacement(20, 40, 33, 33))
    }

    @Test
    fun `a slow release settles open only past the share of the way`() {
        val share = 0.4f
        assertFalse(settlesOpen(shift = -63, openShift = -160, velocity = 0f, flingVelocity = 160f, openShare = share))
        assertFalse(settlesOpen(shift = -64, openShift = -160, velocity = 0f, flingVelocity = 160f, openShare = share))
        assertTrue(settlesOpen(shift = -65, openShift = -160, velocity = 0f, flingVelocity = 160f, openShare = share))
        // The same toward the other side of the line.
        assertTrue(settlesOpen(shift = 65, openShift = 160, velocity = 0f, flingVelocity = 160f, openShare = share))
        assertFalse(settlesOpen(shift = 64, openShift = 160, velocity = 0f, flingVelocity = 160f, openShare = share))
    }

    @Test
    fun `a fling decides against the position, in the direction it goes`() {
        // Barely moved, flung toward open (leftwards for a row that opens to the left).
        assertTrue(settlesOpen(shift = -5, openShift = -160, velocity = -161f, flingVelocity = 160f, openShare = 0.4f))
        // Almost open, flung back toward shut.
        assertFalse(settlesOpen(shift = -150, openShift = -160, velocity = 161f, flingVelocity = 160f, openShare = 0.4f))
        // A fling no faster than the threshold leaves it to the position.
        assertFalse(settlesOpen(shift = -5, openShift = -160, velocity = -160f, flingVelocity = 160f, openShare = 0.4f))
        assertTrue(settlesOpen(shift = 5, openShift = 160, velocity = 161f, flingVelocity = 160f, openShare = 0.4f))
    }

    @Test
    fun `a row with nothing to reveal never opens`() {
        assertFalse(settlesOpen(shift = 0, openShift = 0, velocity = 1000f, flingVelocity = 0f, openShare = 0.4f))
    }
}
