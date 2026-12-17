package app.airnox.vault.chain

import io.github.censync.hh.BaseDigest
import io.github.censync.hh.Fingerprint
import io.github.censync.hh.FrameStyle
import io.github.censync.hh.HhException
import io.github.censync.hh.HhImage
import io.github.censync.hh.RenderOptions
import io.github.censync.hh.Shape

/** The hh (Humanized Hash) picture of an address as this device shows it: [HumanHashInput] in, pixels and a tag
 * out. The pure half of `ui/components/HashImage` (as `transport/QrRaster` is of `QrSymbolImage`), so what must
 * match the desktop byte for byte is tested on the JVM. Public data only. */
object HumanHashPicture {

    /** The mode, universal, is chosen in [fingerprint]; this is the rest of the look. */
    val LOOK: RenderOptions = RenderOptions(
        shape = Shape.SQUARE,
        frame = FrameStyle.ROUNDED,
        backgroundAlpha = 0,
    )

    /** One rendered picture: its pixels, `A << 24 | R << 16 | G << 8 | B` with straight alpha, and its tag, which
     * a screen announces but never draws. */
    class Picture internal constructor(val image: HhImage, val tag: String) {
        val sizePx: Int get() = image.width

        /** The pixels as Android's `Bitmap.createBitmap` takes them; a new array on every call. */
        fun argb(): IntArray = image.toArgb()
    }

    /** The universal fingerprint of [input]: the 32 bytes the picture and the tag are drawn from. */
    fun fingerprint(input: HumanHashInput.Canonical): Fingerprint =
        Fingerprint.universal(digests.get(input, ::baseDigest))

    /** The slow step, uncached: the kind picks the library's entry point. */
    internal fun baseDigest(input: HumanHashInput.Canonical): BaseDigest {
        val bytes = input.bytes()
        return when (input.kind) {
            HumanHashInput.Kind.BINARY -> BaseDigest.of(bytes)
            HumanHashInput.Kind.TEXT -> BaseDigest.ofUtf8(bytes)
        }
    }

    /** Enough for every address one screen shows and the screen before it. A Bitcoin transaction with more outputs
     * than this only recomputes the oldest ones. */
    internal const val DIGEST_CACHE_CAPACITY = 32

    internal val digests = HumanHashDigestCache(DIGEST_CACHE_CAPACITY)

    /** [input]'s picture at [sizePx] x [sizePx] in [LOOK], with its tag. Returns null if the library refuses,
     * which a size inside 16..1024 cannot cause. */
    fun render(input: HumanHashInput.Canonical, sizePx: Int): Picture? = try {
        val fp = fingerprint(input)
        Picture(fp.render(sizePx, LOOK), displayTag(fp))
    } catch (_: HhException) {
        null
    }

    /** The tag as a person reads it, `K7Q-M2X`: the library's six characters split in two. */
    fun displayTag(fp: Fingerprint): String {
        val tag = fp.tag
        return tag.substring(0, TAG_HALF) + "-" + tag.substring(TAG_HALF)
    }

    /** The smallest and largest square the library renders. */
    const val MIN_SIZE_PX = 16
    const val MAX_SIZE_PX = 1024

    private const val TAG_HALF = 3
}
