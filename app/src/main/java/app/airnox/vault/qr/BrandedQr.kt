package app.airnox.vault.qr

import androidx.annotation.ColorInt
import androidx.annotation.VisibleForTesting
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/** The AirNox-branded QR symbol: error correction level H with the product mark in the centre. It owns one symbol,
 * and [clear] wipes it: call it when the screen goes. */
class BrandedQr(
    private val theme: Theme,
    logo: Logo?,
    style: Style,
    private val source: QrModuleSource,
) {
    /** The light-field levels the user switches to tame the screen; ordinals match `QrBacking` WHITE / SOFT / DIM. */
    enum class Level { NORMAL, SOFT, DIM }

    /** The colours, opaque ARGB from the resources: [ink] paints modules and finders, one light field per [Level]. */
    data class Theme(
        @ColorInt val ink: Int,
        @ColorInt val normal: Int,
        @ColorInt val soft: Int,
        @ColorInt val dim: Int,
    )

    /** The geometry, radii in modules. */
    data class Style(
        val ecc: QrEcc = QrEcc.H,
        val quietZone: Int = 2,
        val moduleRadius: Double = 0.25,
        val finderRadius: Double = 1.0,
        val logoShare: Double = 0.17,
        val logoSpend: Double = 0.4,
    )

    /** The product mark as straight (non-premultiplied) ARGB pixels, as `Bitmap.getPixels` returns them. */
    class Logo(val width: Int, val height: Int, argb: IntArray) {
        internal val argb: IntArray = argb.copyOf()

        init {
            require(width > 0 && height > 0 && argb.size == width * height) { "a logo needs width * height pixels" }
        }
    }

    private val style: Style = style.copy(
        quietZone = style.quietZone.coerceIn(0, MAX_QUIET_ZONE),
        moduleRadius = style.moduleRadius.coerceIn(0.0, 0.5),
        finderRadius = style.finderRadius.coerceIn(0.0, 3.5),
        logoShare = style.logoShare.coerceIn(0.0, MAX_LOGO_SHARE),
        logoSpend = style.logoSpend.coerceIn(0.0, 1.0),
    )
    private val logo: Logo? = logo
    private var modules: QrModules? = null

    /** The light field the next [render] paints. */
    var level: Level = Level.NORMAL

    /** Whether the symbol held was set by [setSecret]. */
    @VisibleForTesting
    var isSecret: Boolean = false
        private set

    /** The side of the square cleared for the logo, in modules; 0 when the symbol carries none. */
    var logoModules: Int = 0
        private set

    init {
        checkField(theme.normal, "normal")
        checkField(theme.soft, "soft")
        checkField(theme.dim, "dim")
    }

    val isEmpty: Boolean get() = modules == null

    /** The symbol version, 1..40; 0 when empty. */
    val version: Int get() = modules?.version ?: 0

    /** The symbol side in modules without the quiet zone; 0 when empty. */
    val symbolModules: Int get() = modules?.size ?: 0

    /** The symbol side in modules with the quiet zone; 0 when empty. A view's size is best a multiple of it. */
    val sideModules: Int get() = modules?.let { it.size + 2 * style.quietZone } ?: 0

    /** Encodes the UTF-8 bytes of [text] (an address, a payment URI) at the smallest version that holds them and
     * the logo: never under 5 with a logo, one up where a version's blocks would lose too many (15 to 16 at the
     * defaults). */
    fun setText(text: String) {
        val bytes = text.encodeToByteArray()
        try {
            encode(bytes, secret = false)
        } finally {
            bytes.fill(0)
        }
    }

    /** Does what [setText] does for a secret held in [payload], which the caller owns and wipes. The core reads it
     * into locked memory; the matrix it returns is wiped by [clear] and by the next set. */
    fun setSecret(payload: ByteArray) {
        encode(payload, secret = true)
    }

    /** Drops the symbol, wiping its modules. */
    fun clear() {
        modules?.wipe()
        modules = null
        isSecret = false
        logoModules = 0
    }

    /** The light field of [level]. */
    @ColorInt
    fun field(level: Level = this.level): Int = when (level) {
        Level.NORMAL -> theme.normal
        Level.SOFT -> theme.soft
        Level.DIM -> theme.dim
    }

    /** Renders the symbol into the largest square at most [maxSide] pixels wide in which every module is a whole
     * number of pixels. For a secret the pixels are its picture: the caller wipes them ([QrPixels.wipe]). */
    fun render(maxSide: Int): QrPixels? {
        val symbol = modules ?: return null
        if (maxSide <= 0 || maxSide > MAX_RENDER_SIDE) return null
        val n = symbol.size
        val unit = maxSide / (n + 2 * style.quietZone)
        if (unit < 1) return null
        val extent = unit * (n + 2 * style.quietZone)

        val fieldArgb = opaque(field())
        val pixels = IntArray(extent * extent)
        pixels.fill(fieldArgb)
        val paint = ModulePainter(pixels, extent, unit, unit * style.quietZone, fieldArgb, opaque(theme.ink))

        // The finders and the logo square are drawn on their own; to the modules around them they are light.
        val zoneLo = if (logoModules > 0) n / 2 - logoModules / 2 else n
        val zoneHi = if (logoModules > 0) n / 2 + logoModules / 2 else -1
        fun excluded(x: Int, y: Int): Boolean {
            val finder = (x < 7 && y < 7) || (x >= n - 7 && y < 7) || (x < 7 && y >= n - 7)
            return finder || (x in zoneLo..zoneHi && y in zoneLo..zoneHi)
        }
        fun dark(x: Int, y: Int): Boolean =
            x >= 0 && y >= 0 && x < n && y < n && !excluded(x, y) && symbol.darkAt(x, y)

        val radius = style.moduleRadius * unit
        val rounded = radius >= 0.5
        for (y in 0 until n) {
            for (x in 0 until n) {
                if (excluded(x, y)) continue
                if (dark(x, y)) {
                    var round = 0
                    if (rounded) {
                        if (!dark(x - 1, y) && !dark(x, y - 1)) round = round or 1
                        if (!dark(x + 1, y) && !dark(x, y - 1)) round = round or 2
                        if (!dark(x - 1, y) && !dark(x, y + 1)) round = round or 4
                        if (!dark(x + 1, y) && !dark(x, y + 1)) round = round or 8
                    }
                    paint.darkModule(x, y, round, radius)
                } else if (rounded) {
                    for (dy in intArrayOf(-1, 1)) {
                        for (dx in intArrayOf(-1, 1)) {
                            if (dark(x + dx, y) && dark(x, y + dy) && dark(x + dx, y + dy)) {
                                paint.fillet(x, y, dx, dy, radius)
                            }
                        }
                    }
                }
            }
        }

        val finderRadius = style.finderRadius * unit
        paint.finder(0, 0, finderRadius)
        paint.finder(n - 7, 0, finderRadius)
        paint.finder(0, n - 7, finderRadius)

        val mark = logo
        if (logoModules > 0 && mark != null) {
            val zone = logoModules.toDouble() * unit
            val centre = paint.origin + zoneLo.toDouble() * unit + zone / 2.0
            val target = floor(style.logoShare * n * unit).toInt()
            if (target > 0) drawLogo(pixels, extent, mark, target, centre)
        }
        return QrPixels(extent, unit, pixels)
    }

    private fun checkField(@ColorInt fieldColor: Int, name: String) {
        val ratio = contrastRatio(theme.ink, fieldColor)
        require(relativeLuminance(theme.ink) < relativeLuminance(fieldColor) && ratio >= MIN_CONTRAST) {
            "the ink on the $name field has contrast $ratio, a lighter field of at least $MIN_CONTRAST is required"
        }
    }

    // The smallest version the payload fits; then, while the logo's square would cost a block more than the budget,
    // the next one, rather than a smaller logo. No version that fits: the payload's own, plain.
    private fun encode(payload: ByteArray, secret: Boolean) {
        var chosen = MIN_VERSION
        while (chosen < MAX_VERSION && payload.size > source.maxByteCapacity(style.ecc, chosen)) chosen++

        var logoSide = 0
        if (logo != null && style.logoShare > 0.0 && style.logoSpend > 0.0) {
            for (v in chosen..MAX_VERSION) {
                val zone = logoZone(style.logoShare, symbolSide(v))
                if (source.maxOverlaySide(v, style.ecc, zone, style.logoSpend) == zone) {
                    chosen = v
                    logoSide = zone
                    break
                }
            }
        }

        val next = source.encode(payload, style.ecc, chosen)
        modules?.wipe()
        modules = next
        isSecret = secret
        logoModules = logoSide
    }

    companion object {
        /** The least WCAG contrast between the ink and every field the constructor accepts. */
        const val MIN_CONTRAST = 4.5

        /** The largest image [render] makes, in pixels per side. */
        const val MAX_RENDER_SIDE = 4096

        private const val MIN_VERSION = 1
        private const val MAX_VERSION = 40
        private const val MAX_QUIET_ZONE = 16
        private const val MAX_LOGO_SHARE = 0.4

        // The finder's inner shapes, as shares of its outer corner radius: the light ring's inner edge and the eye.
        private const val HOLE_RADIUS_SHARE = 0.55
        private const val EYE_RADIUS_SHARE = 0.75

        // The least light margin between the logo and the modules around its square, in modules.
        private const val LOGO_GAP = 0.5

        /** The WCAG 2 contrast ratio of two opaque colours, 1 (equal) to 21 (black on white). */
        fun contrastRatio(@ColorInt a: Int, @ColorInt b: Int): Double {
            val la = relativeLuminance(a)
            val lb = relativeLuminance(b)
            return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
        }

        // Modules per side of a version: 21 for version 1, four more for each one after.
        internal fun symbolSide(version: Int): Int = QrModules.MIN_SIZE + 4 * (version - 1)

        // The square cleared for the logo on a symbol `size` modules wide: the logo and LOGO_GAP all round, rounded up
        // to the odd module count a centred square takes.
        internal fun logoZone(share: Double, size: Int): Int {
            val zone = ceil(share * size + 2.0 * LOGO_GAP - 1e-9).toInt()
            return if (zone % 2 == 0) zone + 1 else zone
        }

        private fun channelLuminance(c8: Int): Double {
            val c = c8 / 255.0
            return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }

        private fun relativeLuminance(@ColorInt c: Int): Double =
            0.2126 * channelLuminance(red(c)) + 0.7152 * channelLuminance(green(c)) + 0.0722 * channelLuminance(blue(c))

        private fun red(c: Int): Int = (c ushr 16) and 0xFF
        private fun green(c: Int): Int = (c ushr 8) and 0xFF
        private fun blue(c: Int): Int = c and 0xFF
        private fun alpha(c: Int): Int = (c ushr 24) and 0xFF
        private fun argb(r: Int, g: Int, b: Int): Int = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        private fun opaque(c: Int): Int = c or (0xFF shl 24)

        // Signed distance from p (relative to the box centre) to a box of half-side `h` with corners rounded by `r`.
        private fun roundedBoxDistance(px: Double, py: Double, h: Double, r: Double): Double {
            val qx = abs(px) - (h - r)
            val qy = abs(py) - (h - r)
            val ox = max(qx, 0.0)
            val oy = max(qy, 0.0)
            return sqrt(ox * ox + oy * oy) + min(max(qx, qy), 0.0) - r
        }

        // Pixel coverage from a signed distance: a one-pixel ramp centred on the edge, so grid edges stay crisp.
        private fun coverage(distance: Double): Double = (0.5 - distance).coerceIn(0.0, 1.0)

        // The logo, resampled once to `target` pixels on its longer side, laid over the image centred on `centre`
        // with its alpha (source-over onto an opaque field).
        private fun drawLogo(pixels: IntArray, extent: Int, logo: Logo, target: Int, centre: Double) {
            val w = if (logo.width >= logo.height) target else max(1, target * logo.width / logo.height)
            val h = if (logo.height >= logo.width) target else max(1, target * logo.height / logo.width)
            val cols = taps(logo.width, w)
            val rows = taps(logo.height, h)
            val left = Math.round(centre - w / 2.0).toInt()
            val top = Math.round(centre - h / 2.0).toInt()
            for (ty in 0 until h) {
                val y = top + ty
                if (y !in 0 until extent) continue
                for (tx in 0 until w) {
                    val x = left + tx
                    if (x !in 0 until extent) continue
                    var a = 0.0
                    var r = 0.0
                    var g = 0.0
                    var b = 0.0
                    val row = rows[ty]
                    val col = cols[tx]
                    for (i in row.sources.indices) {
                        val sy = row.sources[i]
                        val wy = row.weights[i]
                        for (j in col.sources.indices) {
                            val s = logo.argb[sy * logo.width + col.sources[j]]
                            val weight = wy * col.weights[j]
                            val sa = alpha(s) / 255.0 * weight
                            a += sa
                            r += red(s) * sa
                            g += green(s) * sa
                            b += blue(s) * sa
                        }
                    }
                    if (a <= 0.0) continue
                    val d = pixels[y * extent + x]
                    val keep = 1.0 - a.coerceAtMost(1.0)
                    pixels[y * extent + x] = argb(
                        Math.round(r + red(d) * keep).toInt().coerceIn(0, 255),
                        Math.round(g + green(d) * keep).toInt().coerceIn(0, 255),
                        Math.round(b + blue(d) * keep).toInt().coerceIn(0, 255),
                    )
                }
            }
        }

        // The source pixels behind each of `dst` output pixels and their weights: the covered area when shrinking (a
        // box filter, which a 256-to-60 reduction needs), the two nearest when growing (bilinear).
        private fun taps(src: Int, dst: Int): Array<Taps> {
            val scale = src.toDouble() / dst
            return Array(dst) { i ->
                if (scale >= 1.0) {
                    val start = i * scale
                    val end = (i + 1) * scale
                    val first = floor(start).toInt()
                    val last = min(src, ceil(end - 1e-9).toInt())
                    val sources = IntArray(last - first) { first + it }
                    val weights = DoubleArray(sources.size) { k ->
                        (min(end, sources[k] + 1.0) - max(start, sources[k].toDouble())) / scale
                    }
                    Taps(sources, weights)
                } else {
                    val c = (i + 0.5) * scale - 0.5
                    val k = floor(c).toInt()
                    val t = c - k
                    Taps(intArrayOf(k.coerceIn(0, src - 1), (k + 1).coerceIn(0, src - 1)), doubleArrayOf(1.0 - t, t))
                }
            }
        }
    }

    private class Taps(val sources: IntArray, val weights: DoubleArray)

    // Writes the module pixels: one whole number of pixels per module, `origin` the symbol's top-left pixel. Only this
    // class touches the matrix while rendering, and it allocates nothing.
    private class ModulePainter(
        val bits: IntArray,
        val stride: Int,
        val unit: Int,
        val origin: Int,
        val field: Int,
        val ink: Int,
    ) {
        fun mix(cover: Double): Int {
            val a = cover.coerceIn(0.0, 1.0)
            fun ch(f: Int, i: Int): Int = Math.round(f + (i - f) * a).toInt()
            return argb(ch(red(field), red(ink)), ch(green(field), green(ink)), ch(blue(field), blue(ink)))
        }

        // A dark module, its corners rounded where `round` says (bit 0 top-left, 1 top-right, 2 bottom-left, 3
        // bottom-right).
        fun darkModule(mx: Int, my: Int, round: Int, radius: Double) {
            val x0 = origin + mx * unit
            val y0 = origin + my * unit
            if (round == 0 || radius <= 0.0) {
                for (y in y0 until y0 + unit) bits.fill(ink, y * stride + x0, y * stride + x0 + unit)
                return
            }
            val h = unit / 2.0
            for (y in y0 until y0 + unit) {
                for (x in x0 until x0 + unit) {
                    val px = x + 0.5 - (x0 + h)
                    val py = y + 0.5 - (y0 + h)
                    val corner = (if (px < 0) 0 else 1) or (if (py < 0) 0 else 2)
                    val r = if ((round shr corner) and 1 != 0) radius else 0.0
                    bits[y * stride + x] = mix(coverage(roundedBoxDistance(px, py, h, r)))
                }
            }
        }

        // A light module's inner corner where its two neighbours and the diagonal one are dark: ink fills the gap
        // between the corner and a fillet of `radius`. (dx, dy) point from the module towards that corner.
        fun fillet(mx: Int, my: Int, dx: Int, dy: Int, radius: Double) {
            val span = ceil(radius).toInt()
            val x0 = origin + mx * unit
            val y0 = origin + my * unit
            val cornerX = if (dx > 0) (x0 + unit).toDouble() else x0.toDouble()
            val cornerY = if (dy > 0) (y0 + unit).toDouble() else y0.toDouble()
            val cx = cornerX - dx * radius
            val cy = cornerY - dy * radius
            val xs = if (dx > 0) x0 + unit - span else x0
            val ys = if (dy > 0) y0 + unit - span else y0
            for (y in ys until ys + span) {
                for (x in xs until xs + span) {
                    val px = x + 0.5 - cx
                    val py = y + 0.5 - cy
                    if (px * dx <= 0.0 || py * dy <= 0.0) continue
                    val cover = (sqrt(px * px + py * py) - radius + 0.5).coerceIn(0.0, 1.0)
                    if (cover > 0.0) bits[y * stride + x] = mix(cover)
                }
            }
        }

        // A finder pattern whose top-left module is (mx, my): the 7x7 ring and the 3x3 eye as rounded boxes.
        fun finder(mx: Int, my: Int, outer: Double) {
            val x0 = origin + mx * unit
            val y0 = origin + my * unit
            val cx = x0 + 3.5 * unit
            val cy = y0 + 3.5 * unit
            val hole = outer * HOLE_RADIUS_SHARE
            val eye = min(outer * EYE_RADIUS_SHARE, 1.5 * unit)
            for (y in y0 until y0 + 7 * unit) {
                for (x in x0 until x0 + 7 * unit) {
                    val px = x + 0.5 - cx
                    val py = y + 0.5 - cy
                    val ring = coverage(roundedBoxDistance(px, py, 3.5 * unit, outer)) -
                        coverage(roundedBoxDistance(px, py, 2.5 * unit, hole))
                    val centre = coverage(roundedBoxDistance(px, py, 1.5 * unit, eye))
                    bits[y * stride + x] = mix(ring.coerceIn(0.0, 1.0) + centre)
                }
            }
        }
    }
}
