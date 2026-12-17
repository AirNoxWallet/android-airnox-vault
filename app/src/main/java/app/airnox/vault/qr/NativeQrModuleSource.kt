package app.airnox.vault.qr

/** [QrModuleSource] over the native encoder. The payload is copied into locked memory and encoded there; the
 * matrix comes back as a Java array that the returned [QrModules] owns. Stateless and thread-safe. */
object NativeQrModuleSource : QrModuleSource {
    init {
        System.loadLibrary("airnox_vault")
    }

    override fun encode(payload: ByteArray, ecc: QrEcc, minVersion: Int): QrModules {
        val cells = nativeEncode(payload, ecc.code, minVersion)
        return QrModules(sideOf(cells.size), cells)
    }

    override fun maxByteCapacity(ecc: QrEcc, version: Int): Int = nativeMaxByteCapacity(ecc.code, version)

    override fun maxOverlaySide(version: Int, ecc: QrEcc, wantedSide: Int, spend: Double): Int =
        nativeMaxOverlaySide(version, ecc.code, wantedSide, spend)

    override fun alignmentPositions(version: Int): IntArray = nativeAlignmentPositions(version)

    // The matrix is square by construction; its side is the root of the cell count.
    private fun sideOf(cells: Int): Int {
        var side = QrModules.MIN_SIZE
        while (side * side < cells) side += 4
        return side
    }

    @JvmStatic
    private external fun nativeEncode(payload: ByteArray, ecc: Int, minVersion: Int): ByteArray

    @JvmStatic
    private external fun nativeMaxByteCapacity(ecc: Int, version: Int): Int

    @JvmStatic
    private external fun nativeMaxOverlaySide(version: Int, ecc: Int, wanted: Int, spend: Double): Int

    @JvmStatic
    private external fun nativeAlignmentPositions(version: Int): IntArray
}
