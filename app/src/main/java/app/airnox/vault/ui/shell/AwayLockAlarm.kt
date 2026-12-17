package app.airnox.vault.ui.shell

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock

/** The system's [AwayAlarm]: one inexact alarm that may run while the device idles and wakes it, on the clock that
 * counts deep sleep, delivered to [AwayLockReceiver]. Being inexact, it may come late in any state, the device
 * awake included, and minutes late in Doze; the host's check on return still locks a vault whose time has passed. */
internal class AwayLockAlarm(context: Context) : AwayAlarm {
    private val app = context.applicationContext
    private val alarms = app.getSystemService(AlarmManager::class.java)
    private val deadline = PendingIntent.getBroadcast(
        app,
        0,
        Intent(app, AwayLockReceiver::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    override fun set(atElapsedMs: Long) =
        alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, atElapsedMs, deadline)

    override fun cancel() = alarms.cancel(deadline)
}

/** Hands the deadline while away to [AppPresence.awayDeadline] and holds the broadcast until it has finished. */
class AwayLockReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        AppPresence.awayDeadline(SystemClock.elapsedRealtime()) { pending.finish() }
    }
}
