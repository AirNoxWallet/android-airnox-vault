package app.airnox.vault.ui.notify

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.annotation.VisibleForTesting
import app.airnox.vault.ui.shell.AppPresence
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/** The short haptic and audible cues of the app: a transaction arrived for signing, a sync finished. Synchronous
 * and blocking (the device may prepare a player), so it runs on [AttentionCues]'s own thread, never on a drive
 * thread. A failing device is ignored: a cue is never worth a crash. */
class AttentionCue(private val device: Device) {

    /** The platform side of a cue; the JVM test supplies a fake. Every call may block. */
    interface Device {
        /** One of the [AudioManager] RINGER_MODE_* constants. */
        fun ringerMode(): Int

        /** One of the [NotificationManager] INTERRUPTION_FILTER_* constants. */
        fun interruptionFilter(): Int

        /** Whether the app is in front of the person. */
        fun inForeground(): Boolean

        /** Whether a held request's notification can be posted ([RequestNotifier.canPost]). */
        fun canPostNotifications(): Boolean

        /** Whether the person turned the requests channel down below an alerting importance, or blocked it. */
        fun requestsChannelMuted(): Boolean

        fun vibrate(millis: Long)

        fun playNotificationSound()
    }

    /** A transaction is waiting for the person's decision: a short vibration and a short notification sound;
     * without [vibrate], the sound alone. */
    fun signRequestArrived(vibrate: Boolean = true) {
        val notified = !ask(true) { device.inForeground() } && ask(false) { device.canPostNotifications() }
        if (notified || ask(true) { device.requestsChannelMuted() } || !interruptible()) return
        if (vibrate) guarded { device.vibrate(SIGN_REQUEST_VIBRATION_MS) }
        if (ringerMode() == AudioManager.RINGER_MODE_NORMAL) guarded { device.playNotificationSound() }
    }

    /** A sync ended: one short vibration, no sound. */
    fun syncFinished() {
        if (!interruptible()) return
        guarded { device.vibrate(SYNC_VIBRATION_MS) }
    }

    private fun interruptible(): Boolean {
        val filter = ask(NotificationManager.INTERRUPTION_FILTER_ALL) { device.interruptionFilter() }
        val open = filter == NotificationManager.INTERRUPTION_FILTER_ALL ||
            filter == NotificationManager.INTERRUPTION_FILTER_UNKNOWN
        return open && ringerMode() != AudioManager.RINGER_MODE_SILENT
    }

    // An unreadable ringer is treated as silent: when the state is unknown, make no noise.
    private fun ringerMode(): Int = ask(AudioManager.RINGER_MODE_SILENT) { device.ringerMode() }

    private inline fun <T> ask(fallback: T, read: () -> T): T = try {
        read()
    } catch (_: RuntimeException) {
        fallback
    }

    private inline fun guarded(block: () -> Unit) {
        try {
            block()
        } catch (_: RuntimeException) {
            // The vibrator or the sound service refused; the cue is dropped.
        }
    }

    companion object {
        const val SIGN_REQUEST_VIBRATION_MS = 200L
        const val SYNC_VIBRATION_MS = 80L

        /** The longest the sound plays: a long custom notification sound is cut to a short cue. */
        const val MAX_SOUND_MS = 1000L
    }
}

/** The process-wide cue, installed by the host activity; before that every call is a no-op (a JVM test puts its
 * own in through [replace]). */
object AttentionCues {
    @Volatile
    private var cue: AttentionCue? = null

    private val worker: Executor by lazy {
        Executors.newSingleThreadExecutor { r -> Thread(r, "AttentionCue").apply { isDaemon = true } }
    }

    /** Install the Android-backed cue; idempotent. */
    fun install(context: Context) {
        if (cue == null) cue = AttentionCue(AndroidCueDevice(context.applicationContext))
    }

    /** Put [replacement] in place of the installed cue, or none with null; the JVM tests' seam. */
    @VisibleForTesting
    internal fun replace(replacement: AttentionCue?) {
        cue = replacement
    }

    fun signRequestArrived(vibrate: Boolean = true) {
        val c = cue ?: return
        worker.execute { c.signRequestArrived(vibrate) }
    }

    fun syncFinished() {
        val c = cue ?: return
        worker.execute { c.syncFinished() }
    }
}

/** [AttentionCue.Device] over the platform: the vibrator on the notification usage, so the person's setting
 * governs it, and the default notification sound once, for at most [AttentionCue.MAX_SOUND_MS]. Cue thread only. */
internal class AndroidCueDevice(private val context: Context) : AttentionCue.Device {
    private val audio get() = context.getSystemService(AudioManager::class.java)
    private val notifications get() = context.getSystemService(NotificationManager::class.java)

    private val vibrator: Vibrator? by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }

    private val notificationAudio: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_NOTIFICATION)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()

    // Where a sound is cut at its length; the player's own listeners run on the main thread too.
    private val stopper = Handler(Looper.getMainLooper())

    // The player still sounding, so a second cue stops it rather than overlapping; guarded by this.
    private var playing: MediaPlayer? = null

    override fun ringerMode(): Int = audio.ringerMode

    override fun interruptionFilter(): Int = notifications.currentInterruptionFilter

    override fun inForeground(): Boolean = AppPresence.foreground

    override fun canPostNotifications(): Boolean = RequestNotifier.canPost(context)

    override fun requestsChannelMuted(): Boolean {
        // No channel yet means none was ever turned down: it is created alerting.
        val channel = notifications.getNotificationChannel(RequestNotifier.CHANNEL_REQUESTS) ?: return false
        return channel.importance < NotificationManager.IMPORTANCE_DEFAULT
    }

    override fun vibrate(millis: Long) {
        val v = vibrator?.takeIf { it.hasVibrator() } ?: return
        val effect = VibrationEffect.createOneShot(millis, VibrationEffect.DEFAULT_AMPLITUDE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            v.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_NOTIFICATION))
        } else {
            @Suppress("DEPRECATION")
            v.vibrate(effect, notificationAudio)
        }
    }

    override fun playNotificationSound() {
        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION) ?: return
        synchronized(this) { playing?.let { playing = null; it.release() } }
        val player = MediaPlayer()
        try {
            player.setAudioAttributes(notificationAudio)
            player.setDataSource(context, uri)
            player.setOnCompletionListener { done(it) }
            player.setOnErrorListener { mp, _, _ -> done(mp); true }
            player.prepare()
            synchronized(this) { playing = player }
            player.start()
            stopper.postDelayed({ done(player) }, AttentionCue.MAX_SOUND_MS)
        } catch (_: Exception) {
            // No sound file, or the audio service refused it: no sound this time.
            done(player)
        }
    }

    // Release a player that finished or failed; the completion listener calls it on the main thread.
    private fun done(player: MediaPlayer) {
        synchronized(this) { if (playing === player) playing = null }
        player.release()
    }
}
