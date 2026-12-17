package app.airnox.vault.ui.notify

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import app.airnox.vault.MainActivity
import app.airnox.vault.R
import app.airnox.vault.diag.Log
import app.airnox.vault.ui.session.HeldEnd
import app.airnox.vault.ui.session.HeldKind
import app.airnox.vault.ui.session.HeldRequestAnnouncer

/** The system notification for a request held while the app is away, with a countdown and nothing of the request
 * but its kind. Cancelled when the request ends or the app comes forward. Thread-safe. */
class RequestNotifier(
    context: Context,
    private val inForeground: () -> Boolean,
    private val nowMs: () -> Long = { SystemClock.elapsedRealtime() },
    private val wallMs: () -> Long = { System.currentTimeMillis() },
) : HeldRequestAnnouncer {

    private val app = context.applicationContext
    private val manager = NotificationManagerCompat.from(app)

    private class Held(val kind: HeldKind, val deadlineAtMs: Long)

    // Guarded by itself: every held request by token, so a presence change can post or take down each one.
    private val held = LinkedHashMap<Long, Held>()

    override fun onHeld(kind: HeldKind, token: Long, deadlineAtMs: Long) {
        synchronized(held) { held[token] = Held(kind, deadlineAtMs) }
        if (!inForeground()) postHeld(kind, deadlineAtMs)
    }

    override fun onEnded(token: Long, why: HeldEnd) {
        val gone = synchronized(held) { held.remove(token) } ?: return
        val id = RequestNotices.id(gone.kind)
        val notice = RequestNotices.ended(gone.kind, why)?.takeIf { !inForeground() }
        if (notice == null) manager.cancel(id) else post(id, notice, deadlineAtMs = null)
    }

    /** The app came forward ([foreground] true: its screen takes over) or went away (each held request is posted). */
    fun onPresence(foreground: Boolean) {
        val all = synchronized(held) { held.values.toList() }
        all.forEach { if (foreground) manager.cancel(RequestNotices.id(it.kind)) else postHeld(it.kind, it.deadlineAtMs) }
    }

    /** Take down every held request's notification and forget them: the session that held them is gone. */
    fun clear() {
        val all = synchronized(held) { held.values.toList().also { held.clear() } }
        all.forEach { manager.cancel(RequestNotices.id(it.kind)) }
    }

    private fun postHeld(kind: HeldKind, deadlineAtMs: Long) {
        if (deadlineAtMs - nowMs() <= 0L) return
        post(RequestNotices.id(kind), RequestNotices.held(kind), deadlineAtMs)
    }

    private fun post(id: Int, notice: RequestNotice, deadlineAtMs: Long?) {
        if (!canPost(app)) return
        ensureChannels(app)
        val publicVersion = NotificationCompat.Builder(app, CHANNEL_REQUESTS)
            .setSmallIcon(R.drawable.ic_shield)
            .setContentTitle(app.getString(R.string.app_name))
            .setContentText(app.getString(notice.publicBody))
            .build()
        val builder = NotificationCompat.Builder(app, CHANNEL_REQUESTS)
            .setSmallIcon(R.drawable.ic_shield)
            .setContentTitle(app.getString(notice.title))
            .setContentText(app.getString(notice.body))
            .setContentIntent(openApp(app))
            .setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .setPriority(if (notice.alerting) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_LOW)
            .setSilent(!notice.alerting)
        if (deadlineAtMs != null) {
            val remaining = deadlineAtMs - nowMs()
            // The countdown runs on the wall clock the shade draws with; the deadline itself is the monotonic one.
            builder.setWhen(wallMs() + remaining)
                .setShowWhen(true)
                .setUsesChronometer(true)
                .setChronometerCountDown(true)
                .setTimeoutAfter(remaining)
        }
        try {
            manager.notify(id, builder.build())
        } catch (e: SecurityException) {
            Log.w(TAG, "the notification was refused: ${e.message}")
        }
    }

    companion object {
        private const val TAG = "RequestNotifier"
        const val CHANNEL_REQUESTS = "requests"
        const val CHANNEL_LINK = "link"

        /** Whether this app may post at all: the Android 13+ permission, and the person's switch for the app. */
        fun canPost(context: Context): Boolean {
            val granted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
            return granted && NotificationManagerCompat.from(context).areNotificationsEnabled()
        }

        /** Create both channels; idempotent. Requests alert; the link's ongoing notice does not. */
        fun ensureChannels(context: Context) {
            val manager = NotificationManagerCompat.from(context)
            manager.createNotificationChannel(
                NotificationChannelCompat.Builder(CHANNEL_REQUESTS, NotificationManagerCompat.IMPORTANCE_HIGH)
                    .setName(context.getString(R.string.notify_channel_requests))
                    .setDescription(context.getString(R.string.notify_channel_requests_description))
                    .build(),
            )
            manager.createNotificationChannel(
                NotificationChannelCompat.Builder(CHANNEL_LINK, NotificationManagerCompat.IMPORTANCE_LOW)
                    .setName(context.getString(R.string.notify_channel_link))
                    .setDescription(context.getString(R.string.notify_channel_link_description))
                    .build(),
            )
        }

        /** What a tap opens: the one host task (singleTask), where whatever is held is on screen. */
        fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}
