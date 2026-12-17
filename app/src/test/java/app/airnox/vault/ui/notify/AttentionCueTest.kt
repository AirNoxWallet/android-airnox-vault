package app.airnox.vault.ui.notify

import android.app.NotificationManager
import android.media.AudioManager
import org.junit.Assert.assertEquals
import org.junit.Test

/** When a cue vibrates and when it also sounds: the ringer mode, the do-not-disturb filter, whether the app is in
 * front (away, the request's notification is the alert) and whether the person muted the requests channel decide. */
class AttentionCueTest {

    private open class FakeDevice(
        var ringer: Int = AudioManager.RINGER_MODE_NORMAL,
        var filter: Int = NotificationManager.INTERRUPTION_FILTER_ALL,
        var foreground: Boolean = true,
        var canPost: Boolean = true,
        var muted: Boolean = false,
        var failVibrate: Boolean = false,
    ) : AttentionCue.Device {
        val vibrations = mutableListOf<Long>()
        var sounds = 0
        override fun ringerMode() = ringer
        override fun interruptionFilter() = filter
        override fun inForeground() = foreground
        override fun canPostNotifications() = canPost
        override fun requestsChannelMuted() = muted
        override fun vibrate(millis: Long) {
            if (failVibrate) throw IllegalStateException("no vibrator")
            vibrations += millis
        }
        override fun playNotificationSound() {
            sounds++
        }
    }

    @Test
    fun `a sign request in front vibrates and sounds on a normal ringer`() {
        val d = FakeDevice()
        AttentionCue(d).signRequestArrived()
        assertEquals(listOf(AttentionCue.SIGN_REQUEST_VIBRATION_MS), d.vibrations)
        assertEquals(1, d.sounds)
    }

    @Test
    fun `a sign request told not to vibrate only sounds, as the ringer allows`() {
        val d = FakeDevice()
        AttentionCue(d).signRequestArrived(vibrate = false)
        assertEquals(0, d.vibrations.size)
        assertEquals(1, d.sounds)
        val vibrateMode = FakeDevice(ringer = AudioManager.RINGER_MODE_VIBRATE)
        AttentionCue(vibrateMode).signRequestArrived(vibrate = false)
        assertEquals(0, vibrateMode.vibrations.size)
        assertEquals(0, vibrateMode.sounds)
    }

    @Test
    fun `away, the notification alerts and the cue stays quiet`() {
        val d = FakeDevice(foreground = false)
        AttentionCue(d).signRequestArrived()
        assertEquals(0, d.vibrations.size)
        assertEquals(0, d.sounds)
    }

    @Test
    fun `away with no notification possible, the cue is the alert`() {
        val d = FakeDevice(foreground = false, canPost = false)
        AttentionCue(d).signRequestArrived()
        assertEquals(1, d.vibrations.size)
        assertEquals(1, d.sounds)
    }

    @Test
    fun `a muted requests channel silences the sign cue but not the sync cue`() {
        val d = FakeDevice(muted = true)
        AttentionCue(d).signRequestArrived()
        assertEquals(0, d.vibrations.size)
        assertEquals(0, d.sounds)
        AttentionCue(d).syncFinished()
        assertEquals(listOf(AttentionCue.SYNC_VIBRATION_MS), d.vibrations)
    }

    @Test
    fun `vibrate mode keeps the vibration and drops the sound`() {
        val d = FakeDevice(ringer = AudioManager.RINGER_MODE_VIBRATE)
        AttentionCue(d).signRequestArrived()
        assertEquals(1, d.vibrations.size)
        assertEquals(0, d.sounds)
    }

    @Test
    fun `a silent ringer cues nothing`() {
        val d = FakeDevice(ringer = AudioManager.RINGER_MODE_SILENT)
        AttentionCue(d).signRequestArrived()
        AttentionCue(d).syncFinished()
        assertEquals(0, d.vibrations.size)
        assertEquals(0, d.sounds)
    }

    @Test
    fun `do not disturb cues nothing`() {
        val d = FakeDevice(filter = NotificationManager.INTERRUPTION_FILTER_PRIORITY)
        AttentionCue(d).signRequestArrived()
        AttentionCue(d).syncFinished()
        assertEquals(0, d.vibrations.size)
        assertEquals(0, d.sounds)
    }

    @Test
    fun `a finished sync is one short vibration and no sound, in front or away`() {
        val d = FakeDevice(foreground = false)
        AttentionCue(d).syncFinished()
        assertEquals(listOf(AttentionCue.SYNC_VIBRATION_MS), d.vibrations)
        assertEquals(0, d.sounds)
    }

    @Test
    fun `a failing vibrator does not stop the sound or throw`() {
        val d = FakeDevice(failVibrate = true)
        AttentionCue(d).signRequestArrived()
        assertEquals(1, d.sounds)
    }

    @Test
    fun `an unreadable ringer is treated as silent`() {
        val d = object : FakeDevice() {
            override fun ringerMode(): Int = throw IllegalStateException("no audio service")
        }
        AttentionCue(d).signRequestArrived()
        assertEquals(0, d.vibrations.size)
        assertEquals(0, d.sounds)
    }

    @Test
    fun `an unreadable presence is read as in front, so the person is still cued`() {
        val d = object : FakeDevice(canPost = true) {
            override fun inForeground(): Boolean = throw IllegalStateException("unknown")
        }
        AttentionCue(d).signRequestArrived()
        assertEquals(1, d.vibrations.size)
    }
}
