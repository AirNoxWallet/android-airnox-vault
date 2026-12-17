package app.airnox.vault.qr

import androidx.annotation.VisibleForTesting

/** One QR module matrix: [size] x [size] modules, row-major, 1 = dark, no quiet zone. It may be the picture of a
 * secret, so it takes the array it is given without a copy, and [wipe] zeroes it. Not thread-safe. */
class QrModules(val size: Int, private val cells: ByteArray) {
    init {
        require(size in MIN_SIZE..MAX_SIZE && (size - MIN_SIZE) % 4 == 0) { "not a QR symbol side: $size" }
        require(cells.size == size * size) { "a $size x $size symbol needs ${size * size} modules, got ${cells.size}" }
    }

    /** The symbol version, 1..40. */
    val version: Int get() = (size - MIN_SIZE) / 4 + 1

    /** Is the module at column [x], row [y] dark? Out of range throws rather than wrapping onto the next row. */
    @VisibleForTesting
    fun isDark(x: Int, y: Int): Boolean {
        require(x in 0 until size && y in 0 until size) { "module ($x, $y) is outside a $size x $size symbol" }
        return cells[y * size + x] != ZERO
    }

    /** The same as [isDark] for coordinates the renderer has already bounded. */
    internal fun darkAt(x: Int, y: Int): Boolean = cells[y * size + x] != ZERO

    /** Zeroes every module: the symbol reads as all light afterwards. */
    fun wipe() {
        cells.fill(ZERO)
    }

    companion object {
        /** The version-1 side; every version adds four modules. */
        const val MIN_SIZE = 21

        /** The version-40 side. */
        const val MAX_SIZE = 177

        private const val ZERO: Byte = 0
    }
}
