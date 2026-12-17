package app.airnox.vault.qr

/** QR error-correction level. */
enum class QrEcc(val code: Int) {
    L(0),
    M(1),
    Q(2),
    H(3),
}

/** The encoder [BrandedQr] draws from: ISO/IEC 18004 module matrices and the Reed-Solomon facts the logo is sized
 * by. */
interface QrModuleSource {
    /** Encodes all of [payload] in byte mode at [ecc], at the smallest version from [minVersion] to 40 that holds
     * it. Returns a matrix the caller owns and wipes. */
    fun encode(payload: ByteArray, ecc: QrEcc, minVersion: Int): QrModules

    /** The largest byte-mode payload [version] holds at [ecc]; 0 for a version outside 1..40. */
    fun maxByteCapacity(ecc: QrEcc, version: Int): Int

    /** The side of the largest centred square, odd and at most [wantedSide] modules, that an overlay may cover on
     * a [version] symbol at [ecc] while no Reed-Solomon block loses more than [spend] of what it corrects (worst
     * case: every codeword with one module under the square is wrong). 0 when not even three modules fit. */
    fun maxOverlaySide(version: Int, ecc: QrEcc, wantedSide: Int, spend: Double): Int

    /** The alignment-pattern centre coordinates of [version], on both axes; empty for version 1. */
    fun alignmentPositions(version: Int): IntArray
}
