package app.airnox.vault.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import app.airnox.vault.R
import app.airnox.vault.transport.QrScanStats
import app.airnox.vault.ui.theme.Dimens

/** The per-message scan progress: a bar with a "received / total (left, %)" line, counting DISTINCT frame indices
 * of the message being scanned (duplicate re-scans do not advance it). */
@Composable
fun QrScanProgress(stats: QrScanStats, modifier: Modifier = Modifier) {
    Column(modifier = modifier.fillMaxWidth()) {
        if (stats.total > 0) {
            val fraction = (stats.received.toFloat() / stats.total).coerceIn(0f, 1f)
            LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(Dimens.spaceXs))
            val pct = stats.received * 100 / stats.total
            val left = stats.total - stats.received
            FieldRow(
                label = stringResource(R.string.components_frames),
                value = pluralStringResource(
                    R.plurals.components_frames_progress,
                    left,
                    stats.received,
                    stats.total,
                    left,
                    pct,
                ),
                mono = true,
            )
        } else {
            FieldRow(
                label = stringResource(R.string.components_frames),
                value = stringResource(R.string.components_frames_waiting),
                mono = true,
            )
        }
        FieldRow(
            label = stringResource(R.string.components_codes_read),
            value = stats.decoded.toString(),
            mono = true,
        )
        // Only while NOTHING of ours has decoded: one real frame proves the channel works, and a stray symbol
        // in the background after that is noise, not a problem. The threshold keeps a single accidental read
        // from shouting — this wants a run of looks at the same wrong thing, not one blink.
        if (stats.decoded == 0 && stats.foreign >= FOREIGN_SYMBOL_HINT_AT) {
            Spacer(Modifier.height(Dimens.spaceM))
            HintCard(
                stringResource(R.string.components_foreign_symbol),
                tone = NoticeTone.Warning,
            )
        }
    }
}

/** How many foreign symbols before saying so. */
internal const val FOREIGN_SYMBOL_HINT_AT = 5
