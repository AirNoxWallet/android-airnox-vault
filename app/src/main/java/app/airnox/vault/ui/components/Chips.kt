package app.airnox.vault.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import app.airnox.vault.R
import app.airnox.vault.ui.theme.Dimens
import app.airnox.vault.ui.theme.AirNoxTheme
import app.airnox.vault.ui.theme.figures

/** Onboarding step chip, e.g. "2 / 3" (mono). */
@Composable
fun StepChip(step: Int, total: Int, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(Dimens.pill))
            .background(AirNoxTheme.colors.surfaceAlt)
            .padding(horizontal = Dimens.stepChipPaddingH, vertical = Dimens.stepChipPaddingV),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = stringResource(R.string.components_step_chip, step, total),
            style = MaterialTheme.typography.labelSmall.figures(),
            color = AirNoxTheme.colors.textSecondary,
        )
    }
}
