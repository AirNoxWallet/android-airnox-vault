package app.airnox.vault.transport

/** A [QrSymbol] as PIXELS: an 8-bit luminance plane, `0x00` dark and `0xFF` light, quiet zone painted in, so
 * [width] and [height] cover `size + 2 * quietZoneModules` modules per side. */
class QrRaster internal constructor(
    /** Pixels per side of the square image, including the quiet zone. */
    val width: Int,
    /** Same as [width]; the field exists so callers reading it as an image do not have to know it is square. */
    val height: Int,
    /** Edge length of one module in pixels — always an integer, see [of]. */
    val modulePixels: Int,
    luminance: ByteArray,
) {
    private val plane: ByteArray = luminance

    init {
        require(width > 0 && height > 0) { "raster must have positive extent, was ${width}x$height" }
        require(plane.size == width * height) {
            "raster plane must be $width x $height = ${width * height} bytes, was ${plane.size}"
        }
    }

    /** The luminance plane, row-major, one byte per pixel, no padding: `rowStride == width`, `pixStride == 1`. */
    fun luminance(): ByteArray = plane.copyOf()

    /** Luminance of the pixel at ([x], [y]) as an unsigned 0..255 value. */
    fun pixel(x: Int, y: Int): Int {
        require(x in 0 until width && y in 0 until height) { "pixel ($x, $y) is outside ${width}x$height" }
        return plane[y * width + x].toInt() and 0xFF
    }

    /** The same image as opaque ARGB_8888 pixels, row-major, the form `android.graphics.Bitmap` takes. Black and
     * white, never theme colours: a symbol is read by a threshold over a camera image, and a dark theme's colours
     * narrow the gap the binariser needs. */
    fun toArgb(backing: QrBacking = QrBacking.WHITE): IntArray {
        val argb = IntArray(plane.size)
        for (i in plane.indices) {
            // Scaling rather than a light/dark test: exact for this two-tone plane (0x00 stays 0x00,
            // 0xFF becomes the level) and still correct if the raster ever carries intermediate values.
            val v = ((plane[i].toInt() and 0xFF) * backing.light) / 0xFF
            argb[i] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        return argb
    }

    companion object {
        /** Light module value in the luminance plane. */
        const val LIGHT: Byte = 0xFF.toByte()

        /** Dark module value in the luminance plane. */
        const val DARK: Byte = 0x00

        /** Rasterises [symbol] at [modulePixels] pixels per module, with [quietZoneModules] light modules around
         * it. The size is a whole number on purpose: a fractional one makes modules uneven and breaks the
         * decoder's sampling grid. */
        fun of(
            symbol: QrSymbol,
            modulePixels: Int,
            quietZoneModules: Int = QrSymbol.QUIET_ZONE_MODULES,
        ): QrRaster {
            require(modulePixels > 0) { "module size must be at least one pixel, was $modulePixels" }
            require(quietZoneModules >= 0) { "quiet zone cannot be negative, was $quietZoneModules" }
            val modules = symbol.size + 2 * quietZoneModules
            val side = modules * modulePixels
            val plane = ByteArray(side * side) { LIGHT }
            symbol.forEachDarkRun { x, y, length ->
                val left = (x + quietZoneModules) * modulePixels
                val top = (y + quietZoneModules) * modulePixels
                val runWidth = length * modulePixels
                for (row in top until top + modulePixels) {
                    val base = row * side + left
                    java.util.Arrays.fill(plane, base, base + runWidth, DARK)
                }
            }
            return QrRaster(side, side, modulePixels, plane)
        }

    }
}
