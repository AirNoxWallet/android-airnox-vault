package app.airnox.vault.diag

import org.junit.Assert.assertEquals
import org.junit.Test

/** What a release keeps of a failed operation: its words and the cause's type, once per cause. */
class StepLogTest {
    private val cause = IllegalStateException("Dana's desktop bc1qar0srrr7xfkvy5l643lydnw9re59gtzzwf5mdq went away")

    @Test
    fun `a release's fault has the cause's type and none of its words`() {
        assertEquals("open failed: IllegalStateException", faultLine("open failed", cause, debug = false))
        assertEquals("open failed: ${cause.message}", faultLine("open failed", cause, debug = true))
        assertEquals("advertising failed (code 2)", faultLine("advertising failed (code 2)", null, debug = false))
    }

    @Test
    fun `a step is no warning, and a fault is one`() {
        val steps = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        val log = LogcatSteps("test", steps::add, warnings::add)
        log("started")
        log.fault("it failed")
        assertEquals(listOf("started"), steps)
        assertEquals(listOf("it failed"), warnings)
    }

    @Test
    fun `the same fault is written once until a step or another fault`() {
        val warnings = mutableListOf<String>()
        val log = LogcatSteps("test", {}, warnings::add)
        repeat(3) { log.fault("tick failed") }
        assertEquals(listOf("tick failed"), warnings)
        log("a new attempt")
        log.fault("tick failed")
        log.fault("open failed")
        log.fault("tick failed")
        assertEquals(listOf("tick failed", "tick failed", "open failed", "tick failed"), warnings)
    }
}
