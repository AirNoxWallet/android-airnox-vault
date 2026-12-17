package app.airnox.vault.qr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** BrandedQr's own logic on the JVM, with the encoder replaced by [FakeSource]: the theme gate, the version the
 * logo fits, the render contract, the logo's share and opacity, and that a secret's modules are wiped. */
class BrandedQrTest {
    private val theme = BrandedQr.Theme(ink = INK, normal = NORMAL, soft = SOFT, dim = DIM)

    @Test
    fun theAirNoxPaletteClearsTheContrastGateAndAMurkyFieldDoesNot() {
        assertEquals(21.0, BrandedQr.contrastRatio(BLACK, WHITE), 1e-9)
        assertTrue(BrandedQr.contrastRatio(INK, DIM) > 7.0)
        assertEquals(BrandedQr.contrastRatio(INK, DIM), BrandedQr.contrastRatio(DIM, INK), 1e-12)
        BrandedQr(theme, null, BrandedQr.Style(), FakeSource())

        assertThrows(IllegalArgumentException::class.java) {
            BrandedQr(theme.copy(ink = NORMAL, normal = INK), null, BrandedQr.Style(), FakeSource())
        }
        assertThrows(IllegalArgumentException::class.java) {
            BrandedQr(theme.copy(dim = MURKY), null, BrandedQr.Style(), FakeSource())
        }
    }

    @Test
    fun aShortTextStartsAtVersionFiveWithTheLogo() {
        val qr = branded()
        qr.setText("a")
        assertEquals(5, qr.version)
        assertEquals(BrandedQr.logoZone(0.17, 37), qr.logoModules)
        assertEquals(1, qr.logoModules % 2)
    }

    @Test
    fun aVersionWhoseBudgetTheLogoBreaksIsSkippedNotShrunkInto() {
        val source = FakeSource()
        val qr = branded(source = source)
        qr.setText("x".repeat(FakeSource.BYTES_PER_VERSION * 15))
        assertEquals(16, qr.version)
        assertEquals(BrandedQr.logoZone(0.17, BrandedQr.symbolSide(16)), qr.logoModules)
    }

    @Test
    fun withoutALogoEveryPayloadTakesItsOwnVersion() {
        val qr = BrandedQr(theme, null, BrandedQr.Style(), FakeSource())
        qr.setText("a")
        assertEquals(1, qr.version)
        assertEquals(0, qr.logoModules)
        val stingy = branded(style = BrandedQr.Style(logoSpend = 0.0))
        stingy.setText("a")
        assertEquals(1, stingy.version)
        assertEquals(0, stingy.logoModules)
    }

    @Test
    fun overCapacityIsRefusedAndTheSymbolHeldStays() {
        val qr = branded()
        qr.setText("a")
        assertThrows(IllegalArgumentException::class.java) {
            qr.setText("x".repeat(FakeSource.BYTES_PER_VERSION * 40 + 1))
        }
        assertEquals(5, qr.version)
    }

    @Test
    fun theImageIsExactlyQuietZoneSymbolQuietZoneAndNeverOverTheSideAskedFor() {
        val qr = branded()
        assertNull(qr.render(400))
        qr.setText("a")
        assertEquals(37, qr.symbolModules)
        assertEquals(41, qr.sideModules)
        assertNull(qr.render(40))
        assertNull(qr.render(0))
        assertNull(qr.render(BrandedQr.MAX_RENDER_SIDE + 1))
        assertEquals(41, qr.render(41)?.side)
        val image = qr.render(450)!!
        assertEquals(10, image.modulePixels)
        assertEquals(410, image.side)
    }

    @Test
    fun eachLevelPaintsItsFieldTheQuietZoneAndTheFinderEyeInInk() {
        val qr = branded()
        qr.setText("a")
        val fields = listOf(BrandedQr.Level.NORMAL to NORMAL, BrandedQr.Level.SOFT to SOFT, BrandedQr.Level.DIM to DIM)
        for ((level, field) in fields) {
            qr.level = level
            assertEquals(field, qr.field())
            val image = qr.render(450)!!
            val unit = image.modulePixels
            val quiet = 2 * unit
            for (i in 0 until image.side) {
                for (k in 0 until quiet) {
                    assertEquals(field, image.pixel(i, k))
                    assertEquals(field, image.pixel(k, i))
                    assertEquals(field, image.pixel(i, image.side - 1 - k))
                    assertEquals(field, image.pixel(image.side - 1 - k, i))
                }
            }
            val eye = quiet + 3 * unit + unit / 2
            assertEquals(INK, image.pixel(eye, eye))
        }
    }

    @Test
    fun theSameSymbolRendersTheSamePixels() {
        val qr = branded()
        qr.setText("the same")
        assertTrue(qr.render(450)!!.argb.contentEquals(qr.render(450)!!.argb))
    }

    @Test
    fun squareModulesAreTwoToneOutsideTheLogo() {
        val qr = BrandedQr(theme, null, BrandedQr.Style(moduleRadius = 0.0, finderRadius = 0.0), FakeSource())
        qr.setText("two tone")
        val image = qr.render(300)!!
        assertTrue(image.argb.all { it == INK || it == NORMAL })
        val rounded = BrandedQr(theme, null, BrandedQr.Style(), FakeSource())
        rounded.setText("two tone")
        assertFalse(rounded.render(300)!!.argb.all { it == INK || it == NORMAL })
    }

    @Test
    fun theLogoIsOneShareOfTheSymbolOnEveryVersion() {
        val qr = branded()
        for (versionWanted in listOf(5, 8, 12, 20, 30, 40)) {
            qr.setText("x".repeat(FakeSource.BYTES_PER_VERSION * versionWanted))
            val image = qr.render(qr.sideModules * 6)!!
            val n = qr.symbolModules
            val centreRow = (2 + n / 2) * 6 + 3
            val lo = (2 + n / 2 - qr.logoModules / 2) * 6
            val hi = lo + qr.logoModules * 6
            val inked = (lo until hi).filter { image.pixel(it, centreRow) != NORMAL }
            val width = inked.last() - inked.first() + 1
            assertTrue("version ${qr.version}: $width px", abs(width - 0.17 * n * 6) <= 2.0)
        }
    }

    @Test
    fun theLogoSitsOnTheBareFieldAndIsOpaque() {
        val qr = branded()
        qr.setText("a")
        val unit = 10
        val lo = (2 + 37 / 2 - qr.logoModules / 2) * unit
        val hi = lo + qr.logoModules * unit
        val probe = (lo + hi) / 2
        var mark: Int? = null
        for (level in BrandedQr.Level.entries) {
            qr.level = level
            val image = qr.render(450)!!
            for (i in lo until hi) {
                for (k in 0 until unit / 2 - 1) {
                    assertEquals(qr.field(), image.pixel(i, lo + k))
                    assertEquals(qr.field(), image.pixel(lo + k, i))
                }
            }
            // The test logo is one opaque colour: a box filter keeps it exact, and no field shows through.
            assertEquals(LOGO_BLUE, image.pixel(probe, probe))
            if (mark == null) mark = image.pixel(probe, probe)
            assertEquals(mark, image.pixel(probe, probe))
        }
    }

    @Test
    fun aSecretsModulesAreWipedWhenReplacedAndWhenCleared() {
        val source = FakeSource()
        val qr = branded(source = source)
        val secret = "correct horse battery staple".encodeToByteArray()
        qr.setSecret(secret)
        assertTrue(qr.isSecret)
        val first = source.issued.last()
        assertTrue(anyDark(first))

        qr.setText("public")
        assertFalse(qr.isSecret)
        assertFalse(anyDark(first))

        qr.setSecret(secret)
        val second = source.issued.last()
        qr.clear()
        assertTrue(qr.isEmpty)
        assertEquals(0, qr.logoModules)
        assertFalse(anyDark(second))
        assertNull(qr.render(450))
    }

    @Test
    fun wipedPixelsAreZero() {
        val qr = branded()
        qr.setSecret("secret".encodeToByteArray())
        val image = qr.render(300)
        assertNotNull(image)
        image!!.wipe()
        assertTrue(image.argb.all { it == 0 })
        assertNotEquals(0, qr.render(300)!!.pixel(0, 0))
    }

    private fun branded(style: BrandedQr.Style = BrandedQr.Style(), source: FakeSource = FakeSource()) =
        BrandedQr(theme, testLogo(), style, source)

    private fun anyDark(m: QrModules): Boolean =
        (0 until m.size).any { y -> (0 until m.size).any { x -> m.isDark(x, y) } }

    // A 64-pixel opaque square with transparent corners, standing in for the app icon.
    private fun testLogo(): BrandedQr.Logo {
        val side = 64
        val argb = IntArray(side * side) { i ->
            val x = i % side
            val y = i / side
            val corner = (x < 6 || x >= side - 6) && (y < 6 || y >= side - 6)
            if (corner) 0 else LOGO_BLUE
        }
        return BrandedQr.Logo(side, side, argb)
    }

    /** An encoder that knows the layout but not the code: [BYTES_PER_VERSION] bytes per version, pseudo-random
     * modules, every logo square fitting from version 5 on except at 15, and ISO's alignment positions. */
    private class FakeSource : QrModuleSource {
        val issued = mutableListOf<QrModules>()

        override fun encode(payload: ByteArray, ecc: QrEcc, minVersion: Int): QrModules {
            require(minVersion in 1..40) { "minVersion $minVersion" }
            var version = minVersion
            while (payload.size > maxByteCapacity(ecc, version)) {
                require(version < 40) { "over capacity" }
                version++
            }
            val size = BrandedQr.symbolSide(version)
            var state = payload.fold(17L) { h, b -> h * 31 + b }
            val cells = ByteArray(size * size) {
                state = state * 6364136223846793005L + 1442695040888963407L
                if ((state ushr 33) and 1L == 1L) 1 else 0
            }
            return QrModules(size, cells).also { issued += it }
        }

        override fun maxByteCapacity(ecc: QrEcc, version: Int): Int =
            if (version in 1..40) BYTES_PER_VERSION * version else 0

        override fun maxOverlaySide(version: Int, ecc: QrEcc, wantedSide: Int, spend: Double): Int =
            if (version >= 5 && version != 15) wantedSide else 0

        override fun alignmentPositions(version: Int): IntArray {
            if (version <= 1) return IntArray(0)
            val count = version / 7 + 2
            val step = (version * 8 + count * 3 + 5) / (count * 4 - 4) * 2
            val positions = IntArray(count)
            positions[0] = 6
            var p = BrandedQr.symbolSide(version) - 7
            for (i in count - 1 downTo 1) {
                positions[i] = p
                p -= step
            }
            return positions
        }

        companion object {
            const val BYTES_PER_VERSION = 20
        }
    }

    private companion object {
        const val INK = 0xFF0B1533.toInt()
        const val NORMAL = 0xFFEAF2FB.toInt()
        const val SOFT = 0xFFC6D3E2.toInt()
        const val DIM = 0xFF93A4C3.toInt()
        const val MURKY = 0xFF3A4560.toInt()
        const val BLACK = 0xFF000000.toInt()
        const val WHITE = 0xFFFFFFFF.toInt()
        const val LOGO_BLUE = 0xFF1A5C9A.toInt()
    }
}
