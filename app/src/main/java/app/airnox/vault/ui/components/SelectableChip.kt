package app.airnox.vault.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import app.airnox.vault.R
import app.airnox.vault.ui.theme.Dimens
import app.airnox.vault.ui.theme.AirNoxTheme

/** A pill-shaped single choice that exposes its selected state to accessibility (so a screen reader announces
 * which option is active). */
@Composable
fun SelectableChip(
    label: String,
    isSelected: Boolean,
    modifier: Modifier = Modifier,
    unselectedColor: Color = AirNoxTheme.colors.surfaceAlt,
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(Dimens.pill))
            .background(if (isSelected) AirNoxTheme.colors.accentSelected else unselectedColor)
            .clickable(role = Role.Button, onClickLabel = stringResource(R.string.components_select, label)) { onClick() }
            .semantics { selected = isSelected }
            .padding(horizontal = Dimens.selectableChipPaddingH, vertical = Dimens.selectableChipPaddingV),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
            color = if (isSelected) AirNoxTheme.colors.onAccent else AirNoxTheme.colors.textSecondary,
        )
    }
}
