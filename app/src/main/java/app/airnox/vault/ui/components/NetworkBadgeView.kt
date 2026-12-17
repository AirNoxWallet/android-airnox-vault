package app.airnox.vault.ui.components

import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import app.airnox.vault.R
import app.airnox.vault.ui.theme.networkColorsOf

/** A chain's badge (NetworkBadge), sized by its layout (`@dimen/network_badge`, or `network_badge_row` in a row):
 * the chain's bundled logo when there is one, named by its ticker for a screen reader; else the ticker on the
 * network's colour. Main thread only. */
class NetworkBadgeView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs, 0, R.style.Widget_AirNox_NetworkBadge) {

    private val logo: ImageView
    private val tickerView: TextView

    init {
        LayoutInflater.from(context).inflate(R.layout.view_network_badge, this, true)
        logo = findViewById(R.id.network_logo)
        tickerView = findViewById(R.id.network_ticker)
        clipToOutline = true
    }

    /** The chain's ticker, as the chain roster spells it. */
    var ticker: String = ""
        set(value) {
            field = value
            val logoRes = chainLogoOf(value)
            if (logoRes != null) {
                logo.setImageResource(logoRes)
                logo.contentDescription = value
                logo.visibility = View.VISIBLE
                tickerView.visibility = View.GONE
                backgroundTintList = ContextCompat.getColorStateList(context, android.R.color.transparent)
            } else {
                val colours = networkColorsOf(value)
                tickerView.text = value.uppercase()
                tickerView.setTextColor(ContextCompat.getColor(context, colours.onColor))
                tickerView.visibility = View.VISIBLE
                logo.visibility = View.GONE
                backgroundTintList = ContextCompat.getColorStateList(context, colours.bg)
            }
        }
}
