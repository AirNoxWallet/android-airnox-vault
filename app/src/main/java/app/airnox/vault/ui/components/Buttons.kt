package app.airnox.vault.ui.components

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import app.airnox.vault.ui.theme.Dimens
import app.airnox.vault.ui.theme.AirNoxTheme

/** Primary accent action. */
@Composable
fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = Dimens.buttonHeight),
        shape = RoundedCornerShape(Dimens.radiusButton),
        colors = ButtonDefaults.buttonColors(
            containerColor = AirNoxTheme.colors.accentSelected,
            contentColor = AirNoxTheme.colors.onAccent,
        ),
    ) {
        Text(text = text, style = MaterialTheme.typography.labelLarge)
    }
}

/** Low-emphasis text action (e.g. "Reject" on the signing screen — deliberately not a filled container so it is
 * hard to hit by reflex; the confirming action is the deliberate gesture). */
@Composable
fun LowEmphasisButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    danger: Boolean = false,
    enabled: Boolean = true,
) {
    TextButton(onClick = onClick, modifier = modifier, enabled = enabled) {
        Text(
            text = text,
            color = if (danger) AirNoxTheme.colors.danger else AirNoxTheme.colors.textSecondary,
            // Danger keeps the button's medium: a way out in red is never a thin word.
            style = MaterialTheme.typography.labelLarge.let { if (danger) it else it.copy(fontWeight = FontWeight.Normal) },
        )
    }
}
