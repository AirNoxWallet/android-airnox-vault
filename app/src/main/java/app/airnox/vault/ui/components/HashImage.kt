package app.airnox.vault.ui.components

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import app.airnox.vault.R
import app.airnox.vault.chain.HumanHashInput
import app.airnox.vault.chain.HumanHashPicture
import app.airnox.vault.ui.theme.Dimens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** An address's picture, the one the desktop draws for the same address. A null input draws nothing, and a picture
 * from a previous input never shows. */
@Composable
fun HashImage(
    input: HumanHashInput.Canonical?,
    modifier: Modifier = Modifier,
) {
    val sidePx = with(LocalDensity.current) { Dimens.hashSide.roundToPx() }
        .coerceIn(HumanHashPicture.MIN_SIZE_PX, HumanHashPicture.MAX_SIZE_PX)

    // A picture drawn for the address that was on screen a moment ago is the one failure this component exists to
    // prevent. The result also carries what it was rendered for, and is shown only while that still matches.
    var rendered by remember(input, sidePx) { mutableStateOf<Rendered?>(null) }
    LaunchedEffect(input, sidePx) {
        // On the main thread whatever runs the effect: a test's compose rule resumes an effect on the thread its
        // last hop ended on, and the picture's state must not be written from a pool thread.
        withContext(Dispatchers.Main.immediate) {
            val canonical = input ?: return@withContext
            rendered = withContext(Dispatchers.Default) {
                HumanHashPicture.render(canonical, sidePx)?.let { picture ->
                    val bitmap = Bitmap.createBitmap(
                        picture.argb(),
                        picture.sizePx,
                        picture.sizePx,
                        Bitmap.Config.ARGB_8888,
                    ).asImageBitmap()
                    Rendered(canonical, sidePx, bitmap, picture.tag)
                }
            }
        }
    }
    val shown = rendered?.takeIf { it.input == input && it.sidePx == sidePx }

    // THE TAG IS FOR THE SCREEN READER ONLY.
    val description = shown?.let { stringResource(R.string.components_hash_picture, it.tag) }
    Canvas(
        modifier = modifier
            .size(Dimens.hashSide)
            .semantics {
                testTag = HASH_IMAGE_TEST_TAG
                description?.let { contentDescription = it }
            },
    ) {
        shown?.let { drawHashBitmap(it.bitmap) }
    }
}

/** The test tag of every [HashImage], drawn or empty. */
const val HASH_IMAGE_TEST_TAG = "hash_image"

/** A finished render, carrying what it was rendered for so a stale one can be recognised. */
internal class Rendered(
    val input: HumanHashInput.Canonical,
    val sidePx: Int,
    val bitmap: ImageBitmap,
    val tag: String,
)

/** Blit [bitmap] 1:1, centred, unfiltered: it was rendered at this size, and any scale would resample it. */
private fun DrawScope.drawHashBitmap(bitmap: ImageBitmap) {
    val left = ((size.width - bitmap.width) / 2f).toInt()
    val top = ((size.height - bitmap.height) / 2f).toInt()
    drawImage(
        image = bitmap,
        srcOffset = IntOffset.Zero,
        srcSize = IntSize(bitmap.width, bitmap.height),
        dstOffset = IntOffset(maxOf(0, left), maxOf(0, top)),
        dstSize = IntSize(bitmap.width, bitmap.height),
        filterQuality = FilterQuality.None,
    )
}
