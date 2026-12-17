package app.airnox.vault.transport

import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The symbol value type: how native module data is read back, and what it refuses. It is the only thing standing
 * between a native array and a renderer that indexes it, so a wrong side length or a shared buffer would surface
 * as a mis-drawn symbol — which on this link is not an error message but a camera that never locks on. */
class QrSymbolTest {

    /** Row-major, 3x3, dark at (1,0) and (0,2). */
    private fun sample() = QrSymbol(
        3,
        byteArrayOf(
            0, 1, 0,
            0, 0, 0,
            1, 0, 0,
        ),
    )

    @Test
    fun `modules are read row-major, x is the column and y is the row`() {
        // A transposed read would still be square and still pass a size check, so the orientation is pinned:
        // a mirrored symbol is a symbol no scanner recovers.
        val symbol = sample()
        assertTrue(symbol.isDark(1, 0))
        assertTrue(symbol.isDark(0, 2))
        assertFalse(symbol.isDark(0, 1))
        assertFalse(symbol.isDark(2, 0))
    }

    @Test
    fun `the module array is copied in, so a later mutation cannot change what was drawn`() {
        val modules = byteArrayOf(1, 0, 0, 0)
        val symbol = QrSymbol(2, modules)

        modules.fill(0)

        assertTrue("the symbol kept its own copy", symbol.isDark(0, 0))
    }

    @Test
    fun `a non-square module count is refused`() {
        // The matrix is square only by the encoder's construction; nothing in the array itself says so, which
        // is exactly why the side length is carried and checked rather than derived.
        assertThrows(IllegalArgumentException::class.java) { QrSymbol(3, ByteArray(8)) }
        assertThrows(IllegalArgumentException::class.java) { QrSymbol(3, ByteArray(10)) }
    }

    @Test
    fun `a non-positive side is refused`() {
        assertThrows(IllegalArgumentException::class.java) { QrSymbol(0, ByteArray(0)) }
        assertThrows(IllegalArgumentException::class.java) { QrSymbol(-1, ByteArray(0)) }
    }

    @Test
    fun `reading outside the matrix is refused rather than wrapping onto another row`() {
        // Row-major indexing turns an out-of-range x into a module from the NEXT row — a silently plausible
        // wrong answer, which is the worst kind here.
        val symbol = sample()
        assertThrows(IllegalArgumentException::class.java) { symbol.isDark(3, 0) }
        assertThrows(IllegalArgumentException::class.java) { symbol.isDark(0, 3) }
        assertThrows(IllegalArgumentException::class.java) { symbol.isDark(-1, 0) }
        assertThrows(IllegalArgumentException::class.java) { symbol.isDark(0, -1) }
    }

    @Test
    fun `any non-zero module byte reads as dark`() {
        // The encoder emits 0/1, but the contract is "non-zero = dark" (the core's own reader tests `!= 0`), and
        // reading it as `== 1` would blank modules the moment that representation widened.
        assertTrue(QrSymbol(1, byteArrayOf(0x7F)).isDark(0, 0))
        assertTrue(QrSymbol(1, byteArrayOf(0xFF.toByte())).isDark(0, 0))
        assertFalse(QrSymbol(1, byteArrayOf(0)).isDark(0, 0))
    }
}
