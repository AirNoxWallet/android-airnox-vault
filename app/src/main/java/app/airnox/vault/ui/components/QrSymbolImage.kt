package app.airnox.vault.ui.components

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import app.airnox.vault.transport.QrBacking
import app.airnox.vault.transport.QrRaster
import app.airnox.vault.transport.QrSymbol

/** Draws one QR symbol at the largest whole-pixel module size that fits, quiet zone included. The caller owns the
 * brightness and the size: a dim panel is the usual cause of a transfer that never completes. */
@Composable
fun QrSymbolImage(
    symbol: QrSymbol,
    modifier: Modifier = Modifier,
    quietZoneModules: Int = QrSymbol.QUIET_ZONE_MODULES,
    backing: QrBacking = QrBacking.WHITE,
) {
    // Keyed by the symbol instance, the quiet zone and the backing: a carousel hands a NEW symbol per
    // frame, so this recomputes exactly once per frame shown and not once per recomposition — and once
    // more when the reader across the table changes how bright the field should be.
    val bitmap: ImageBitmap = remember(symbol, quietZoneModules, backing) {
        // One pixel per module here: the raster carries the geometry, the draw below carries the scale, and
        // rasterising at display resolution would allocate megabytes per animated frame for no gain.
        val raster = QrRaster.of(symbol, modulePixels = 1, quietZoneModules = quietZoneModules)
        Bitmap.createBitmap(raster.toArgb(backing), raster.width, raster.height, Bitmap.Config.ARGB_8888)
            .asImageBitmap()
    }

    Canvas(modifier = modifier) { drawQrBitmap(bitmap) }
}

/** Draws [bitmap] centred, scaled by the largest whole number that fits both axes, unfiltered and never below 1. */
private fun DrawScope.drawQrBitmap(bitmap: ImageBitmap) {
    val scale = maxOf(
        1,
        minOf(size.width.toInt() / bitmap.width, size.height.toInt() / bitmap.height),
    )
    val drawn = IntSize(bitmap.width * scale, bitmap.height * scale)
    val left = ((size.width - drawn.width) / 2f).toInt()
    val top = ((size.height - drawn.height) / 2f).toInt()
    drawImage(
        image = bitmap,
        srcOffset = IntOffset.Zero,
        srcSize = IntSize(bitmap.width, bitmap.height),
        dstOffset = IntOffset(maxOf(0, left), maxOf(0, top)),
        dstSize = drawn,
        filterQuality = FilterQuality.None,
    )
}
