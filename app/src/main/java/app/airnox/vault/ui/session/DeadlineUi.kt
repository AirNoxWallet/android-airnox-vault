package app.airnox.vault.ui.session

import android.os.Build
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.annotation.StringRes
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.airnox.vault.R
import app.airnox.vault.ui.theme.Dimens
import app.airnox.vault.ui.theme.AirNoxTheme

/** The countdown of a held question, shared by the signing confirm and the address verify. Unanswered, a signature
 * is declined and a verification abandoned, so the desktop can ask again. */
@Composable
internal fun DeadlineRow(
    elapsedMs: Long,
    totalMs: Long,
    answered: Boolean,
    @StringRes whatHappensAtZero: Int,
) {
    if (!ConfirmDeadline.isBounded(totalMs)) return
    Column(Modifier.fillMaxWidth().padding(bottom = Dimens.spaceM)) {
        if (answered) {
            Text(
                text = stringResource(ANSWER_SENT),
                style = MaterialTheme.typography.labelSmall,
                color = AirNoxTheme.colors.textSecondary,
            )
            return@Column
        }
        LinearProgressIndicator(
            progress = { ConfirmDeadline.fraction(elapsedMs, totalMs) },
            modifier = Modifier.fillMaxWidth(),
        )
        val seconds = ConfirmDeadline.remainingSeconds(elapsedMs, totalMs)
        Text(
            text = stringResource(
                R.string.session_deadline_line,
                stringResource(whatHappensAtZero),
                seconds / 60,
                seconds % 60,
            ),
            style = MaterialTheme.typography.labelSmall,
            color = AirNoxTheme.colors.textSecondary,
            modifier = Modifier.padding(top = Dimens.spaceXs),
        )
    }
}

/** The window this device gives THIS user, from the platform's own accessibility answer. */
@Composable
internal fun rememberHeldRequestWindowMs(): Long {
    val context = LocalContext.current
    return remember(context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            ConfirmDeadline.DEFAULT_TOTAL_MS
        } else {
            val manager = context.getSystemService(AccessibilityManager::class.java)
            val recommended = manager?.getRecommendedTimeoutMillis(
                ConfirmDeadline.DEFAULT_TOTAL_MS.toInt(),
                AccessibilityManager.FLAG_CONTENT_CONTROLS,
            ) ?: ConfirmDeadline.DEFAULT_TOTAL_MS.toInt()
            ConfirmDeadline.windowFor(recommended)
        }
    }
}
