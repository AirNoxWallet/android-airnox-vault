package app.airnox.vault.qr

import androidx.annotation.VisibleForTesting

/** A rendered symbol: [side] x [side] opaque ARGB_8888 pixels, row-major. It may be the picture of a secret: the
 * holder copies it into a bitmap and calls [wipe] straight away. Not thread-safe. */
class QrPixels internal constructor(
    val side: Int,
    val modulePixels: Int,
    internal val argb: IntArray,
) {
    init {
        require(side > 0 && modulePixels > 0) { "an image needs a positive side and module: $side, $modulePixels" }
        require(argb.size == side * side) { "a $side x $side image needs ${side * side} pixels, got ${argb.size}" }
    }

    /** The ARGB colour at column [x], row [y]. */
    @VisibleForTesting
    fun pixel(x: Int, y: Int): Int {
        require(x in 0 until side && y in 0 until side) { "pixel ($x, $y) is outside $side x $side" }
        return argb[y * side + x]
    }

    /** Zeroes every pixel. */
    fun wipe() {
        argb.fill(0)
    }
}
