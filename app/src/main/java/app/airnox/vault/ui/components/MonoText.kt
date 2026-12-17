package app.airnox.vault.ui.components

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.viewinterop.AndroidView
import app.airnox.vault.chain.HumanHashInput
import app.airnox.vault.ui.theme.AirNoxTheme
import app.airnox.vault.ui.theme.figures

/** A value set in figures (addresses, derivation paths, fingerprints, tickers, SAS): Inter with tabular figures
 * and the slashed zero. */
@Composable
fun MonoText(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = AirNoxTheme.colors.textPrimary,
    style: TextStyle = MaterialTheme.typography.bodyMedium,
) {
    Text(
        text = text,
        modifier = modifier,
        color = color,
        style = style.figures(),
    )
}

/** Middle-truncate a long value: "bc1qxy8k…m2v0lk3l". */
fun middleTruncate(value: String, head: Int = 6, tail: Int = 6): String =
    if (value.length <= head + tail + 1) value else "${value.take(head)}…${value.takeLast(tail)}"

/** An address in figures, whole, as an [AddressBlockView]: [picture]'s hh picture (an empty square for null)
 * beside the address in groups on as many lines as it needs, a long press copying it unless it holds a character
 * no address has. */
@Composable
fun MonoAddress(
    address: String,
    modifier: Modifier = Modifier,
    picture: HumanHashInput.Canonical? = null,
) {
    AndroidView(
        factory = { AddressBlockView(it) },
        modifier = modifier.fillMaxWidth().semantics { this[AddressBlockAddress] = address },
        update = { block ->
            block.address = address
            block.picture = picture
        },
    )
}

/** The address an [AddressBlockView] hosted by [MonoAddress] shows, on its wrapper. Never read out. */
val AddressBlockAddress = SemanticsPropertyKey<String>("AddressBlockAddress")
