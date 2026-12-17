package app.airnox.vault.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import app.airnox.vault.R
import app.airnox.vault.ui.theme.Alpha
import app.airnox.vault.ui.theme.Dimens
import app.airnox.vault.ui.theme.AirNoxTheme
import app.airnox.vault.ui.theme.floatResource
import app.airnox.vault.ui.theme.Tracking

/** Supporting body copy (secondary tone). */
@Composable
fun BodyText(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        modifier = modifier,
        style = MaterialTheme.typography.bodyLarge,
        color = AirNoxTheme.colors.textSecondary,
    )
}

/** Notice severity: Info (accent), Warning (amber — advisory/attention), Danger (error/blocking), Success (a step
 * done). */
enum class NoticeTone { Info, Warning, Danger, Success }

/** The brand color for a tone. Shared so notices/rows/rules stay consistent. */
@Composable
fun NoticeTone.color(): Color = when (this) {
    NoticeTone.Info -> AirNoxTheme.colors.accent
    NoticeTone.Warning -> AirNoxTheme.colors.warning
    NoticeTone.Danger -> AirNoxTheme.colors.danger
    NoticeTone.Success -> AirNoxTheme.colors.success
}

/** Tinted notice card, tone-driven. */
@Composable
fun HintCard(
    text: String,
    modifier: Modifier = Modifier,
    tone: NoticeTone = NoticeTone.Info,
    @DrawableRes icon: Int? = null,
    title: String? = null,
    @DrawableRes leadingIcon: Int? = null,
) {
    val tint = tone.color()
    val shape = RoundedCornerShape(Dimens.radiusCard)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(tint.copy(alpha = Alpha.washNotice))
            .padding(horizontal = Dimens.rowPaddingH, vertical = Dimens.rowPaddingV),
    ) {
        if (icon != null) {
            Icon(
                painter = painterResource(icon),
                contentDescription = null,
                tint = tint,
                modifier = Modifier.align(Alignment.CenterHorizontally),
            )
            Spacer(Modifier.height(Dimens.spaceM))
        }
        Row {
            if (leadingIcon != null) {
                Icon(
                    painter = painterResource(leadingIcon),
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(Dimens.iconSize),
                )
                Spacer(Modifier.width(Dimens.spaceL))
            }
            Column(Modifier.weight(1f)) {
                if (title != null) {
                    // Semibold, above the regular row titles: a warning's headline is never lighter than what it warns about.
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = AirNoxTheme.colors.textPrimary,
                    )
                    Spacer(Modifier.height(Dimens.spaceXs))
                }
                Text(text = text, style = MaterialTheme.typography.bodyMedium, color = AirNoxTheme.colors.textPrimary)
            }
        }
    }
}

/** Small upper-case section caption. */
@Composable
fun SectionCaption(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        modifier = modifier,
        style = MaterialTheme.typography.labelSmall.copy(
            fontWeight = FontWeight.Medium,
            letterSpacing = Tracking.of(floatResource(R.dimen.tracking_caps)),
        ),
        color = AirNoxTheme.colors.textTertiary,
    )
}
