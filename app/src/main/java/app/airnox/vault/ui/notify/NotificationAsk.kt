package app.airnox.vault.ui.notify

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.airnox.vault.R
import app.airnox.vault.data.settingsRepository

/** When the notification permission is asked for: once, on Android 13 and later, the first time a card-routed
 * session opens. Refused, the session still runs and its screen says notifications are off. */
internal object NotificationAsk {
    /** Whether to ask now: the platform has the permission, it is not held, and it was never asked (null: not read yet). */
    fun shouldAsk(sdk: Int, granted: Boolean, asked: Boolean?): Boolean =
        sdk >= Build.VERSION_CODES.TIRAMISU && !granted && asked == false

    /** The line the session screen shows: the rationale while asking, the cost while notifications are off. */
    @StringRes
    fun line(asking: Boolean, canPost: Boolean): Int? = when {
        asking -> R.string.session_notifications_rationale
        !canPost -> R.string.session_notifications_off
        else -> null
    }
}

/** Ask for the notification permission once, and return the line the session screen shows ([NotificationAsk.line]). */
@Composable
internal fun rememberNotificationLine(): Int? {
    val context = LocalContext.current
    val settings = remember(context) { settingsRepository(context) }
    val asked by settings.notificationsAsked.collectAsState(initial = null)
    var canPost by remember { mutableStateOf(RequestNotifier.canPost(context)) }
    var asking by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        asking = false
        canPost = RequestNotifier.canPost(context)
    }
    LaunchedEffect(asked) {
        val granted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        if (NotificationAsk.shouldAsk(Build.VERSION.SDK_INT, granted, asked)) {
            asking = true
            settings.setNotificationsAsked()
            launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    // The person may switch them on or off in the system settings while away.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { canPost = RequestNotifier.canPost(context) }
    return NotificationAsk.line(asking, canPost)
}
