package app.airnox.vault.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import app.airnox.vault.ui.theme.Dimens
import app.airnox.vault.ui.theme.AirNoxTheme

/** Shared empty-state block: a neutral icon slot, a title, and a description, centered. */
@Composable
fun EmptyState(title: String, description: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = Dimens.spaceXxxl),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .size(Dimens.emptyStateIcon)
                .clip(CircleShape)
                .background(AirNoxTheme.colors.surfaceAlt),
        )
        Spacer(Modifier.height(Dimens.spaceLg))
        Text(
            title,
            style = MaterialTheme.typography.titleMedium,
            color = AirNoxTheme.colors.textSecondary,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(Dimens.spaceXs))
        Text(
            description,
            style = MaterialTheme.typography.bodyMedium,
            color = AirNoxTheme.colors.textTertiary,
            textAlign = TextAlign.Center,
        )
    }
}
