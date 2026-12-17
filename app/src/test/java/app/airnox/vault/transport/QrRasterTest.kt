package app.airnox.vault.transport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Geometry of the rasteriser, off-device. WHAT THIS SUITE CANNOT DO, stated so the gap is not mistaken for
 * coverage: it never checks that the image DECODES, because [QrSymbol]s only come from the native encoder and this
 * runs on the JVM without it. */
class QrRasterTest {

    /** A symbol whose module (x, y) is dark iff [dark] contains "x,y". */
    private fun symbol(size: Int, vararg dark: Pair<Int, Int>): QrSymbol {
        val cells = ByteArray(size * size)
        dark.forEach { (x, y) -> cells[y * size + x] = 1 }
        return QrSymbol(size, cells)
    }

    @Test
    fun `raster is square and covers the symbol plus two quiet zones`() {
        val raster = QrRaster.of(symbol(21), modulePixels = 3, quietZoneModules = 4)
        assertEquals((21 + 8) * 3, raster.width)
        assertEquals(raster.width, raster.height)
        assertEquals(3, raster.modulePixels)
    }

    @Test
    fun `quiet zone is light on every side`() {
        val raster = QrRaster.of(symbol(21, 0 to 0, 20 to 20), modulePixels = 2, quietZoneModules = 4)
        val edge = 4 * 2
        for (i in 0 until raster.width) {
            // Top and bottom bands, left and right bands: the outermost pixel row/column of each.
            assertEquals("top ($i)", 0xFF, raster.pixel(i, 0))
            assertEquals("bottom ($i)", 0xFF, raster.pixel(i, raster.height - 1))
            assertEquals("left ($i)", 0xFF, raster.pixel(0, i))
            assertEquals("right ($i)", 0xFF, raster.pixel(raster.width - 1, i))
        }
        // ...and the last pixel INSIDE the quiet zone is still light, while the module next to it is dark.
        assertEquals(0xFF, raster.pixel(edge - 1, edge - 1))
        assertEquals(0x00, raster.pixel(edge, edge))
    }

    @Test
    fun `a dark module fills exactly its own square of pixels`() {
        val quiet = 4
        val scale = 5
        val raster = QrRaster.of(symbol(21, 3 to 2), modulePixels = scale, quietZoneModules = quiet)
        val left = (3 + quiet) * scale
        val top = (2 + quiet) * scale
        for (y in top until top + scale) {
            for (x in left until left + scale) {
                assertEquals("inside ($x, $y)", 0x00, raster.pixel(x, y))
            }
        }
        // One pixel out on each axis is light — the module did not bleed.
        assertEquals(0xFF, raster.pixel(left - 1, top))
        assertEquals(0xFF, raster.pixel(left + scale, top))
        assertEquals(0xFF, raster.pixel(left, top - 1))
        assertEquals(0xFF, raster.pixel(left, top + scale))
    }

    @Test
    fun `adjacent dark modules leave no light seam between them`() {
        val quiet = 0
        val scale = 3
        val raster = QrRaster.of(symbol(21, 5 to 5, 6 to 5), modulePixels = scale, quietZoneModules = quiet)
        val left = 5 * scale
        val row = 5 * scale
        for (x in left until left + 2 * scale) {
            assertEquals("run pixel ($x)", 0x00, raster.pixel(x, row))
        }
    }

    @Test
    fun `luminance plane is a copy, so a caller cannot alter what was drawn`() {
        val raster = QrRaster.of(symbol(21, 0 to 0), modulePixels = 1, quietZoneModules = 0)
        val plane = raster.luminance()
        assertEquals(QrRaster.DARK, plane[0])
        plane[0] = QrRaster.LIGHT
        assertEquals("the raster kept its own bytes", 0x00, raster.pixel(0, 0))
    }

    @Test
    fun `argb is opaque grey-scale matching the luminance plane`() {
        val raster = QrRaster.of(symbol(21, 0 to 0), modulePixels = 1, quietZoneModules = 0)
        val argb = raster.toArgb()
        assertEquals(raster.width * raster.height, argb.size)
        assertEquals(0xFF000000.toInt(), argb[0])
        assertEquals(0xFFFFFFFF.toInt(), argb[1])
    }

    @Test
    fun `the backing dims the light field and leaves the dark modules alone`() {
        // The reason the level exists: a camera close to a bright panel meters for the white field and
        // blooms it over the dark modules. Dimming the FIELD is what buys a readable exposure, so a level
        // that touched the modules — or that inverted the pair — would defeat its own purpose.
        val raster = QrRaster.of(symbol(21, 0 to 0), modulePixels = 1, quietZoneModules = 0)
        val dim = raster.toArgb(QrBacking.DIM)
        assertEquals(0xFF000000.toInt(), dim[0])                                    // dark module untouched
        assertEquals(0xFF000000.toInt() or (0xA8 shl 16) or (0xA8 shl 8) or 0xA8, dim[1])
        // Ordered, and every step stays far above the dark modules.
        assertTrue(QrBacking.DIM.light < QrBacking.SOFT.light)
        assertTrue(QrBacking.SOFT.light < QrBacking.WHITE.light)
        assertTrue(QrBacking.DIM.light > 0x80)
        // The default level is full brightness.
        assertEquals(0xFF, QrBacking.WHITE.light)
        assertTrue(raster.toArgb(QrBacking.WHITE).contentEquals(raster.toArgb()))
        // The PLANE is untouched: what a decoder consumes is still full-range black and white.
        assertEquals(0xFF, raster.pixel(1, 0))
    }

    @Test
    fun `an unknown stored backing name falls back to the shipped default`() {
        // A preference read back from an older install, or a hand-edited one, must not leave the app
        // painting a symbol nothing can read.
        assertEquals(QrBacking.WHITE, QrBacking.fromName(null))
        assertEquals(QrBacking.WHITE, QrBacking.fromName(""))
        assertEquals(QrBacking.WHITE, QrBacking.fromName("PITCH_BLACK"))
        assertEquals(QrBacking.DIM, QrBacking.fromName("DIM"))
        assertEquals(QrBacking.SOFT, QrBacking.fromName("SOFT"))
    }

    @Test
    fun `a module smaller than one pixel is refused rather than rounded away`() {
        // The type already excludes a fractional size; what it does not exclude is zero or negative, which
        // would produce an empty or invalid image from a caller's own arithmetic (a view width divided by a
        // module count, say). Refused at the boundary rather than clamped, so the caller sees its own bug.
        listOf(0, -1).forEach { size ->
            var threw = false
            try {
                QrRaster.of(symbol(21), modulePixels = size)
            } catch (expected: IllegalArgumentException) {
                threw = true
            }
            assertTrue("module size $size must be refused", threw)
        }
    }

    @Test
    fun `dark runs are maximal and stay inside their row`() {
        val s = symbol(4, 0 to 0, 1 to 0, 3 to 0, 0 to 1)
        val runs = mutableListOf<Triple<Int, Int, Int>>()
        s.forEachDarkRun { x, y, len -> runs += Triple(x, y, len) }
        assertEquals(listOf(Triple(0, 0, 2), Triple(3, 0, 1), Triple(0, 1, 1)), runs)
    }

    @Test
    fun `a symbol with no dark modules yields a blank field`() {
        val raster = QrRaster.of(symbol(21), modulePixels = 2)
        assertFalse(raster.luminance().any { it == QrRaster.DARK })
    }
}
