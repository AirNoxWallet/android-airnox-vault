package app.airnox.vault.ui.shell

import app.airnox.vault.data.AutoLockPolicy
import org.junit.Assert.assertEquals
import org.junit.Test

/** The auto-lock while the app is away: what each policy does with the deadline. */
class AwayLockTest {
    private val alarms = RecordingAlarm()
    private var locks = 0
    private val away = AwayLock({ alarms }, { locks++ })

    @Test
    fun `a timed policy sets the deadline at its time after the stop`() {
        away.arm(AutoLockPolicy.AFTER_1_MIN, sinceMs = 1_000L)
        away.arm(AutoLockPolicy.AFTER_5_MIN, sinceMs = 2_000L)
        assertEquals(listOf("set:61000", "set:302000"), alarms.calls)
        assertEquals(0, locks)
    }

    @Test
    fun `the never setting sets nothing and cancels what was set`() {
        away.arm(AutoLockPolicy.MANUAL, sinceMs = 1_000L)
        away.arm(null, sinceMs = 1_000L)
        assertEquals(listOf("cancel", "cancel"), alarms.calls)
        assertEquals(0, locks)
    }

    @Test
    fun `immediately locks at the stop and sets nothing`() {
        away.arm(AutoLockPolicy.IMMEDIATELY, sinceMs = 1_000L)
        assertEquals(1, locks)
        assertEquals(emptyList<String>(), alarms.calls)
    }

    @Test
    fun `cancel cancels the deadline`() {
        away.cancel()
        assertEquals(listOf("cancel"), alarms.calls)
    }

    @Test
    fun `with no alarm installed a timed policy sets nothing and locks nothing`() {
        val none = AwayLock({ null }, { locks++ })
        none.arm(AutoLockPolicy.AFTER_1_MIN, sinceMs = 1_000L)
        none.cancel()
        assertEquals(0, locks)
    }
}

/** An [AwayAlarm] that records each call. */
internal class RecordingAlarm : AwayAlarm {
    val calls = mutableListOf<String>()

    override fun set(atElapsedMs: Long) {
        calls += "set:$atElapsedMs"
    }

    override fun cancel() {
        calls += "cancel"
    }
}
