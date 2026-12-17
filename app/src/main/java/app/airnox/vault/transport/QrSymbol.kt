package app.airnox.vault.transport

/** One QR symbol: a square, row-major module matrix, `1` = dark, without a quiet zone. Whoever draws it must leave
 * a light margin, or the decoder will not find it. */
class QrSymbol internal constructor(
    /** Modules per side (`4 * version + 17`, so 21..57 for the encoder's versions 1..10). */
    val size: Int,
    modules: ByteArray,
) {
    private val cells: ByteArray = modules.copyOf()

    init {
        require(size > 0) { "QR symbol side must be positive, was $size" }
        require(cells.size == size * size) {
            "QR symbol must be square: $size x $size needs ${size * size} modules, got ${cells.size}"
        }
    }

    /** Is the module at column [x], row [y] dark? */
    fun isDark(x: Int, y: Int): Boolean {
        require(x in 0 until size && y in 0 until size) { "module ($x, $y) is outside a $size x $size symbol" }
        return cells[y * size + x] != 0.toByte()
    }

    /** Visits every maximal run of dark modules, row by row, as `(x, y, length)`. The callback gets coordinates,
     * never the array, so it cannot alter a symbol that is shown again. */
    fun forEachDarkRun(action: (x: Int, y: Int, length: Int) -> Unit) {
        for (y in 0 until size) {
            var x = 0
            val row = y * size
            while (x < size) {
                if (cells[row + x] == 0.toByte()) {
                    x++
                    continue
                }
                var end = x + 1
                while (end < size && cells[row + end] != 0.toByte()) end++
                action(x, y, end - x)
                x = end
            }
        }
    }

    companion object {
        /** The light border ISO/IEC 18004 requires around a symbol, in modules. See the class note. */
        const val QUIET_ZONE_MODULES = 4
    }
}
