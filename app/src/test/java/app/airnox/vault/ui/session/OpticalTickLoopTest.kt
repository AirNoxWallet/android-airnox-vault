package app.airnox.vault.ui.session

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/** The optical flows' tick loop reads the frame time setting. The pauses are recorded, not waited out. */
class OpticalTickLoopTest {

    @Test
    fun `each pause is the frame time the provider gives at that tick`() {
        var frameMs = 300L
        val pauses = mutableListOf<Long>()
        var ticks = 0
        runBlocking {
            opticalTickLoop(frameMs = { frameMs }, pause = { pauses += it }) {
                ticks++
                if (ticks == 2) frameMs = 750L // the user moved the setting mid-transfer
                ticks == 4
            }
        }
        // Tick 1 -> 300, tick 2 changed it -> 750, tick 3 -> 750, tick 4 ends with no pause after it.
        assertEquals(listOf(300L, 750L, 750L), pauses)
        assertEquals(4, ticks)
    }

    @Test
    fun `a frame time outside the range pauses clamped`() {
        val pauses = mutableListOf<Long>()
        var ticks = 0
        val provided = listOf(0L, 5_000L, 100L)
        runBlocking {
            opticalTickLoop(frameMs = { provided[ticks - 1] }, pause = { pauses += it }) {
                ticks++
                ticks == 4
            }
        }
        assertEquals(listOf(100L, 2_000L, 100L), pauses)
    }

    @Test
    fun `a step that ends the flow ends it without a pause`() {
        val pauses = mutableListOf<Long>()
        runBlocking { opticalTickLoop(frameMs = { 300L }, pause = { pauses += it }) { true } }
        assertEquals(emptyList<Long>(), pauses)
    }
}
