package app.airnox.vault.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import app.airnox.vault.ui.theme.Alpha
import app.airnox.vault.ui.theme.Dimens
import app.airnox.vault.ui.theme.AirNoxTheme
import app.airnox.vault.ui.theme.figures

/** A key/value field row. A [large] value (an amount being signed) is set a step up the type scale. */
@Composable
fun FieldRow(
    label: String,
    value: String,
    mono: Boolean,
    modifier: Modifier = Modifier,
    attested: Boolean = false,
    large: Boolean = false,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .padding(vertical = Dimens.spaceS),
    ) {
        if (attested) {
            Box(
                Modifier
                    .fillMaxHeight()
                    .width(Dimens.fieldRailWidth)
                    .clip(RoundedCornerShape(Dimens.radiusRail))
                    .background(AirNoxTheme.colors.textTertiary.copy(alpha = Alpha.emphasisRail)),
            )
            Spacer(Modifier.width(Dimens.spaceMl))
        }
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = AirNoxTheme.colors.textSecondary)
            Spacer(Modifier.height(Dimens.spaceXxs))
            Text(
                text = value,
                style = when {
                    large -> MaterialTheme.typography.titleMedium.figures()
                    mono -> MaterialTheme.typography.bodyMedium.figures()
                    else -> MaterialTheme.typography.bodyLarge
                },
                color = AirNoxTheme.colors.textPrimary,
            )
        }
    }
}
