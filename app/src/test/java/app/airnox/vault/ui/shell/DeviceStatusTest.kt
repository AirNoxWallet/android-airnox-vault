package app.airnox.vault.ui.shell

import org.junit.Assert.assertEquals
import org.junit.Test

/** The one word the top bar shows, and the priority behind it. */
class DeviceStatusTest {

    private fun status(
        bluetoothOff: Boolean = false,
        advertising: Boolean = false,
        centralConnected: Boolean = false,
        servedRecently: Boolean = false,
        pairing: Boolean = false,
    ) = deviceStatusOf(bluetoothOff, advertising, centralConnected, servedRecently, pairing)

    @Test
    fun `nothing happening is idle`() {
        assertEquals(DeviceStatus.IDLE, status())
    }

    @Test
    fun `advertising with nobody connected is findable`() {
        assertEquals(DeviceStatus.FINDABLE, status(advertising = true))
    }

    @Test
    fun `a connected desktop outranks the advertisement it arrived through`() {
        assertEquals(DeviceStatus.CONNECTED, status(advertising = true, centralConnected = true))
    }

    @Test
    fun `a connected desktop being served reads as syncing`() {
        assertEquals(
            DeviceStatus.SYNCING,
            status(advertising = true, centralConnected = true, servedRecently = true),
        )
    }

    @Test
    fun `served recently says nothing on its own`() {
        // The window outlives the link by design (it is a few seconds wide), so a dropped central must not
        // leave the bar claiming a sync that has nobody on the other end.
        assertEquals(DeviceStatus.IDLE, status(servedRecently = true))
        assertEquals(DeviceStatus.FINDABLE, status(advertising = true, servedRecently = true))
    }

    @Test
    fun `a pairing outranks every session fact`() {
        // A pairing owns the slot the session facts describe, and the responder stands down underneath it.
        assertEquals(DeviceStatus.PAIRING, status(pairing = true))
        assertEquals(
            DeviceStatus.PAIRING,
            status(advertising = true, centralConnected = true, servedRecently = true, pairing = true),
        )
    }

    @Test
    fun `the radio outranks everything, whatever the callbacks last said`() {
        // THE LIVE FAILURE: no disconnect callback arrives when the adapter dies, so every flag below is
        // whatever the last callback left it at. None of them may produce a different answer.
        for (advertising in listOf(false, true)) {
            for (connected in listOf(false, true)) {
                for (served in listOf(false, true)) {
                    for (pairing in listOf(false, true)) {
                        assertEquals(
                            DeviceStatus.BLUETOOTH_OFF,
                            status(
                                bluetoothOff = true,
                                advertising = advertising,
                                centralConnected = connected,
                                servedRecently = served,
                                pairing = pairing,
                            ),
                        )
                    }
                }
            }
        }
    }
}
