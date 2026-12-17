package app.airnox.vault.ui.shell

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The top bar's word as a flow ([deviceStatusFlow]): the facts as they move, and the serving window sampled only
 * while a desktop is connected. */
class DeviceStatusFlowTest {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After
    fun stop() = scope.cancel()

    private val radioOff = MutableStateFlow(false)
    private val advertising = MutableStateFlow(false)
    private val connected = MutableStateFlow(false)
    private val pairing = MutableStateFlow(false)
    @Volatile private var served = false
    @Volatile private var samples = 0

    private fun collect(pollMs: Long = 20L): MutableList<DeviceStatus> {
        val seen = java.util.Collections.synchronizedList(mutableListOf<DeviceStatus>())
        scope.launch {
            deviceStatusFlow(radioOff, advertising, connected, pairing, { samples++; served }, pollMs).collect { seen += it }
        }
        return seen
    }

    @Test
    fun `each fact moves the word, and a repeat is heard once`() {
        val seen = collect()
        assertEquals(listOf(DeviceStatus.IDLE), seen)
        advertising.value = true
        assertEquals(DeviceStatus.FINDABLE, seen.last())
        pairing.value = true
        assertEquals(DeviceStatus.PAIRING, seen.last())
        pairing.value = false
        radioOff.value = true
        assertEquals(DeviceStatus.BLUETOOTH_OFF, seen.last())
        advertising.value = false
        assertEquals("the radio outranks a stale flag; nothing new to say", 5, seen.size)
    }

    @Test
    fun `nothing is sampled while no desktop is connected`() {
        collect()
        advertising.value = true
        assertEquals(0, samples)
    }

    @Test
    fun `a connected desktop that is served reads as syncing, and a disconnect drops it at once`() = runBlocking {
        val seen = collect()
        served = true
        connected.value = true
        withTimeout(2_000L) { while (seen.last() != DeviceStatus.SYNCING) delay(5L) }
        served = false
        withTimeout(2_000L) { while (seen.last() != DeviceStatus.CONNECTED) delay(5L) }
        served = true
        connected.value = false
        assertEquals(DeviceStatus.IDLE, seen.last())
        val after = samples
        delay(100L)
        assertEquals("the ticker stops with the link", after, samples)
        assertTrue(after > 0)
    }

    @Test
    fun `the holder's facts feed the flow`() = runBlocking {
        try {
            DeviceStatusHolder.reportAdvertising(true)
            val status = DeviceStatusHolder.status(MutableStateFlow(false))
            assertEquals(DeviceStatus.FINDABLE, withTimeout(2_000L) { status.first() })
            DeviceStatusHolder.reportPairing(true)
            assertEquals(DeviceStatus.PAIRING, withTimeout(2_000L) { status.first() })
        } finally {
            DeviceStatusHolder.reportPairing(false)
            DeviceStatusHolder.clearSession()
        }
    }
}
