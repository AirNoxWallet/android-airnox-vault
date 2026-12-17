package app.airnox.vault.ui.notify

import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import app.airnox.vault.R
import app.airnox.vault.diag.Log

/** A connected-device foreground service held while a card-routed BLE session is open, so the system does not
 * freeze an app that still serves a desktop. It does no work itself. Holders count ([hold]); the last release
 * stops it. Main thread. */
class LinkService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        RequestNotifier.ensureChannels(this)
        val notification = notification(this, linked)
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        } else {
            0
        }
        try {
            ServiceCompat.startForeground(this, ID_LINK, notification, type)
        } catch (e: RuntimeException) {
            // A platform that refuses (a missing prerequisite permission): the session still runs, only unguarded.
            Log.w(TAG, "the link could not go foreground: ${e.message}")
            stopSelf()
        }
        return START_NOT_STICKY
    }

    companion object {
        private const val TAG = "LinkService"
        const val ID_LINK = 0x5100

        private var holders = 0

        // Whether a desktop is connected to the session that holds the service now; what its notice says.
        private var linked = false

        /** The ongoing notice's title and line: linked to a desktop, or waiting for one. */
        internal fun words(linked: Boolean): Pair<Int, Int> =
            if (linked) R.string.notify_link_title to R.string.notify_link_body
            else R.string.notify_link_waiting_title to R.string.notify_link_waiting_body

        private fun notification(context: Context, linked: Boolean): Notification {
            val (title, body) = words(linked)
            return NotificationCompat.Builder(context, RequestNotifier.CHANNEL_LINK)
                .setSmallIcon(R.drawable.ic_bluetooth)
                .setContentTitle(context.getString(title))
                .setContentText(context.getString(body))
                .setContentIntent(RequestNotifier.openApp(context))
                .setOngoing(true)
                .setSilent(true)
                .build()
        }

        /** The session holding the service has a desktop connected ([linkedNow] true) or is waiting for one: the
         * ongoing notice says which. */
        fun show(context: Context, linkedNow: Boolean) {
            if (linked == linkedNow) return
            linked = linkedNow
            if (holders == 0 || !RequestNotifier.canPost(context)) return
            val app = context.applicationContext
            try {
                NotificationManagerCompat.from(app).notify(ID_LINK, notification(app, linkedNow))
            } catch (e: SecurityException) {
                Log.w(TAG, "the link notice was not updated: ${e.message}")
            }
        }

        /** Hold the service for one session; returns the call that releases it. A refused start is logged. */
        fun hold(context: Context): () -> Unit {
            val app = context.applicationContext
            if (holders++ == 0) {
                try {
                    app.startService(Intent(app, LinkService::class.java))
                } catch (e: RuntimeException) {
                    Log.w(TAG, "the link service did not start: ${e.message}")
                }
            }
            var released = false
            return {
                if (!released) {
                    released = true
                    if (--holders == 0) {
                        linked = false
                        app.stopService(Intent(app, LinkService::class.java))
                    }
                }
            }
        }

        /** How many sessions hold the service now; for tests only. */
        internal fun holdersForTest(): Int = holders
    }
}
