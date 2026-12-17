package app.airnox.vault.ui.theme

import androidx.annotation.ColorRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.colorResource
import app.airnox.vault.R

/** A network badge's fill and the ticker color that stays legible on it. */
@Immutable
data class NetworkStyle(val bg: Color, val onColor: Color)

/** The badge style for a ticker. */
@Composable
@ReadOnlyComposable
fun networkStyleOf(ticker: String): NetworkStyle {
    val res = networkColorsOf(ticker)
    return NetworkStyle(colorResource(res.bg), colorResource(res.onColor))
}

/** [networkStyleOf] as colour resources, for a view: the badge's fill and the ticker colour on it. */
data class NetworkColors(@ColorRes val bg: Int, @ColorRes val onColor: Int)

/** The colour resources of the badge for [ticker]; an unknown ticker gets the neutral fallback. */
fun networkColorsOf(ticker: String): NetworkColors = when (ticker.uppercase()) {
    "BTC" -> NetworkColors(R.color.network_btc, R.color.white)
    "ETH" -> NetworkColors(R.color.network_eth, R.color.white)
    "SOL" -> NetworkColors(R.color.network_sol, R.color.white)
    "TRX" -> NetworkColors(R.color.network_trx, R.color.white)
    "BNB" -> NetworkColors(R.color.network_bnb, R.color.network_bnb_on)
    "TON" -> NetworkColors(R.color.network_ton, R.color.white)
    "SUI" -> NetworkColors(R.color.network_sui, R.color.white)
    else -> NetworkColors(R.color.network_fallback, R.color.white)
}
