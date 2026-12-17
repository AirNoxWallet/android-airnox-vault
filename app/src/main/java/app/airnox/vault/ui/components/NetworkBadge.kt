package app.airnox.vault.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import app.airnox.vault.R
import app.airnox.vault.ui.theme.Dimens
import app.airnox.vault.ui.theme.figures
import app.airnox.vault.ui.theme.networkStyleOf

/** The bundled network logo for a chain [ticker], the same as in the desktop wallet, or null for a chain with no
 *  logo asset — then the text-ticker badge is drawn instead. */
internal fun chainLogoOf(ticker: String): Int? = when (ticker.uppercase()) {
    "BTC" -> R.drawable.chain_bitcoin
    "ETH" -> R.drawable.chain_ethereum
    "TRX" -> R.drawable.chain_tron
    "SOL" -> R.drawable.chain_solana
    "SUI" -> R.drawable.chain_sui
    "TON" -> R.drawable.chain_ton
    else -> null
}

/** Network badge: the chain's real logo when one is bundled, else a text-ticker chip on the network's brand colour
 * (the reference default). */
@Composable
fun NetworkBadge(
    ticker: String,
    modifier: Modifier = Modifier,
    size: Dp = Dimens.networkBadge,
) {
    val logo = chainLogoOf(ticker)
    if (logo != null) {
        Image(
            painter = painterResource(logo),
            contentDescription = ticker,
            modifier = modifier.size(size).clip(RoundedCornerShape(Dimens.badgeRadius)),
        )
        return
    }
    val style = networkStyleOf(ticker)
    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(Dimens.badgeRadius))
            .background(style.bg),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = ticker.uppercase(),
            color = style.onColor,
            style = MaterialTheme.typography.labelSmall.figures().copy(fontWeight = FontWeight.Medium),
            maxLines = 1,
        )
    }
}
