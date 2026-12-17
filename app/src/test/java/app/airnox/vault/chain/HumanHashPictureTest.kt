package app.airnox.vault.chain

import app.airnox.vault.chain.HumanHashInput.Canonical
import app.airnox.vault.chain.HumanHashInput.Kind
import app.airnox.vault.chain.HumanHashPictureVectors.CONTRAST_RECORDS
import app.airnox.vault.chain.HumanHashPictureVectors.LIBRARY_BECH32
import app.airnox.vault.chain.HumanHashPictureVectors.LIBRARY_BECH32_BINARY_TAG
import app.airnox.vault.chain.HumanHashPictureVectors.LIBRARY_BECH32_TEXT_TAG
import app.airnox.vault.chain.HumanHashPictureVectors.LIBRARY_R64_FINGERPRINT
import app.airnox.vault.chain.HumanHashPictureVectors.LIBRARY_R64_SHA256_PNG
import app.airnox.vault.chain.HumanHashPictureVectors.LIBRARY_R64_SHA256_RGBA
import app.airnox.vault.chain.HumanHashPictureVectors.LOOK
import app.airnox.vault.chain.HumanHashPictureVectors.LOOK_FINGERPRINT
import app.airnox.vault.chain.HumanHashPictureVectors.LOOK_INPUT
import app.airnox.vault.chain.HumanHashPictureVectors.LOOK_TAG
import app.airnox.vault.chain.HumanHashPictureVectors.SURFACE_CONTRAST
import app.airnox.vault.chain.HumanHashPictureVectors.TAGS
import io.github.censync.hh.FrameStyle
import io.github.censync.hh.Mode
import io.github.censync.hh.RenderOptions
import io.github.censync.hh.Shape
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/** [HumanHashPicture] against values the library under test had no hand in: [HumanHashPictureVectors], computed
 * with the library's C++ edition (hh-cpp 1.1.0) and its published vectors and contrast arithmetic. */
class HumanHashPictureTest {

    private fun lookInput(): Canonical = HumanHashInput.of(NetworkType.EVM, LOOK_INPUT)!!

    @Test
    fun `the look is universal, square, the rounded frame and transparent`() {
        assertEquals(Shape.SQUARE, HumanHashPicture.LOOK.shape)
        assertEquals(FrameStyle.ROUNDED, HumanHashPicture.LOOK.frame)
        assertEquals(0, HumanHashPicture.LOOK.backgroundAlpha)
        assertEquals(255, HumanHashPicture.LOOK.frameAlpha)
        assertEquals(Mode.UNIVERSAL, HumanHashPicture.fingerprint(lookInput()).mode)
    }

    @Test
    fun `the picture is the desktop's, byte for byte, at 96 and 192 px`() {
        val input = lookInput()
        assertEquals(LOOK_FINGERPRINT, hex(HumanHashPicture.fingerprint(input).toByteArray()))
        assertEquals(setOf(96, 192), LOOK.map { it.sizePx }.toSet())
        for (look in LOOK) {
            val picture = HumanHashPicture.render(input, look.sizePx)!!
            assertEquals(look.sizePx, picture.sizePx)
            assertEquals(LOOK_TAG, picture.tag)
            assertEquals("rgba at ${look.sizePx}", look.sha256Rgba, sha256(picture.image.toRgba()))
            assertEquals("png at ${look.sizePx}", look.sha256Png, sha256(picture.image.encodePng()))
        }
    }

    @Test
    fun `argb is the same pixels in the order a Bitmap takes`() {
        val picture = HumanHashPicture.render(lookInput(), LOOK.first().sizePx)!!
        val rgba = picture.image.toRgba()
        val argb = picture.argb()
        assertEquals(rgba.size / 4, argb.size)
        for (i in argb.indices) {
            val r = rgba[4 * i].toInt() and 0xff
            val g = rgba[4 * i + 1].toInt() and 0xff
            val b = rgba[4 * i + 2].toInt() and 0xff
            val a = rgba[4 * i + 3].toInt() and 0xff
            assertEquals((a shl 24) or (r shl 16) or (g shl 8) or b, argb[i])
        }
        // Transparent means transparent: the corners outside the rounded frame and the cell gaps have alpha 0.
        assertEquals(0, argb[0] ushr 24)
    }

    @Test
    fun `the library reproduces hh-cpp's own universal rounded record`() {
        // vectors.tsv r64 is on an opaque white background, so it pins the rounded frame's geometry in
        // universal mode independently of the transparent look above.
        val fp = io.github.censync.hh.Fingerprint.fromBytes(unhex(LIBRARY_R64_FINGERPRINT), Mode.UNIVERSAL)
        val image = fp.render(64, RenderOptions(Shape.SQUARE, FrameStyle.ROUNDED, 0xFFFFFF, 255, 255))
        assertEquals(LIBRARY_R64_SHA256_RGBA, sha256(image.toRgba()))
        assertEquals(LIBRARY_R64_SHA256_PNG, sha256(image.encodePng()))
    }

    @Test
    fun `the kind picks the entry point, and the other one draws another picture`() {
        val text = HumanHashInput.of(NetworkType.BITCOIN, LIBRARY_BECH32)!!
        assertEquals(Kind.TEXT, text.kind)
        assertEquals(tagOf(LIBRARY_BECH32_TEXT_TAG), HumanHashPicture.displayTag(HumanHashPicture.fingerprint(text)))
        val sameBytesAsBinary = Canonical(Kind.BINARY, text.bytes())
        val binary = HumanHashPicture.displayTag(HumanHashPicture.fingerprint(sameBytesAsBinary))
        assertEquals(tagOf(LIBRARY_BECH32_BINARY_TAG), binary)
        assertNotEquals(tagOf(LIBRARY_BECH32_TEXT_TAG), binary)
    }

    @Test
    fun `every address gives the fingerprint and tag the specification gives`() {
        val misses = TAGS.mapNotNull { v ->
            val input = HumanHashInput.of(v.family, v.address)
                ?: return@mapNotNull "${v.family} ${v.address} (${v.source}): did not parse"
            val fp = HumanHashPicture.fingerprint(input)
            val tag = HumanHashPicture.displayTag(fp)
            if (hex(fp.toByteArray()) == v.fingerprint && tag == v.tag) {
                null
            } else {
                "${v.family} ${v.address} (${v.source}): want ${v.tag} ${v.fingerprint}, got $tag ${hex(fp.toByteArray())}"
            }
        }
        assertTrue(misses.joinToString("\n", "${misses.size} of ${TAGS.size} missed:\n"), misses.isEmpty())
        assertEquals(NetworkType.entries.toSet(), TAGS.map { it.family }.toSet())
    }

    @Test
    fun `every spelling of one address has one tag`() {
        for (group in HumanHashInputVectors.EQUAL_SPELLINGS) {
            val tags = group.spellings.map { spelling ->
                HumanHashPicture.displayTag(HumanHashPicture.fingerprint(HumanHashInput.of(group.family, spelling)!!))
            }.toSet()
            assertEquals("${group.family} ${group.source}: $tags", 1, tags.size)
        }
    }

    @Test
    fun `the library measures contrast as hh-cpp's records say`() {
        assertEquals(21, CONTRAST_RECORDS.size)
        for (c in CONTRAST_RECORDS) {
            val report = RenderOptions(Shape.SQUARE, FrameStyle.NONE, c.backgroundRgb, c.backgroundAlpha, c.frameAlpha)
                .measureContrast(c.pageRgb)
            assertEquals("${c.id} figures", c.figuresX100, report.figuresX100)
            assertEquals("${c.id} frame", c.frameX100, report.frameX100)
        }
    }

    @Test
    fun `the contrast of the look on this app's surfaces is pinned`() {
        val colors = repoFile("app/src/main/res/values/colors.xml").readText()
        for (s in SURFACE_CONTRAST) {
            // The colour is read from the resources, so a changed surface colour fails here.
            val argb = Regex("<color name=\"${s.colorName}\">#([0-9A-Fa-f]{8})</color>").find(colors)
                ?.groupValues?.get(1) ?: error("no ${s.colorName} in colors.xml")
            assertEquals("${s.colorName} moved", s.rgb, argb.substring(2).toInt(16))
            val report = HumanHashPicture.LOOK.measureContrast(s.rgb)
            assertEquals("${s.colorName} figures", s.figuresX100, report.figuresX100)
            assertEquals("${s.colorName} frame", s.frameX100, report.frameX100)
            // Nothing here reaches the library's refusal line for an opaque background.
            assertTrue("${s.colorName} below 2:1", report.figuresX100 >= 200)
        }
        val dark = SURFACE_CONTRAST.single { it.colorName == "dark_surface" }
        assertEquals(284, dark.figuresX100)
    }

    @Test
    fun `a size the library refuses gives null instead of an exception`() {
        val input = lookInput()
        assertNull(HumanHashPicture.render(input, HumanHashPicture.MIN_SIZE_PX - 1))
        assertNull(HumanHashPicture.render(input, HumanHashPicture.MAX_SIZE_PX + 1))
        assertNotNull(HumanHashPicture.render(input, HumanHashPicture.MIN_SIZE_PX))
    }

    @Test
    fun `the tag is spelled as two groups of three, as a screen reader announces it`() {
        assertEquals(LOOK_TAG, HumanHashPicture.displayTag(HumanHashPicture.fingerprint(lookInput())))
        assertEquals(tagOf(HumanHashPicture.fingerprint(lookInput()).tag), LOOK_TAG)
    }

    /** vectors.tsv spells a tag as its six characters; a person reads it split in two. */
    private fun tagOf(six: String): String = six.substring(0, 3) + "-" + six.substring(3)

    private fun repoFile(path: String): File =
        listOf(File("../$path"), File(path)).firstOrNull { it.isFile }
            ?: error("not found from ${File(".").absolutePath}: $path")

    private fun sha256(bytes: ByteArray): String = hex(MessageDigest.getInstance("SHA-256").digest(bytes))

    private fun hex(bytes: ByteArray): String = buildString(bytes.size * 2) {
        for (b in bytes) {
            append(HEX_DIGITS[(b.toInt() shr 4) and 0x0f])
            append(HEX_DIGITS[b.toInt() and 0x0f])
        }
    }

    private fun unhex(s: String): ByteArray = ByteArray(s.length / 2) { i -> s.substring(2 * i, 2 * i + 2).toInt(16).toByte() }

    private companion object {
        const val HEX_DIGITS = "0123456789abcdef"
    }
}
