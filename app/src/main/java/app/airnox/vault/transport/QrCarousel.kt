package app.airnox.vault.transport

/** The DISPLAY half of the animated-QR transport: the frame set being shown and the cursor that cycles it. An
 * over-capacity frame throws on every tick while it stays queued; sizing the channel with
 * `SapQrCodec.maxFramePayload` makes that unreachable, and the caller must not let it escape. */
class QrCarousel(private val encoder: QrFrameEncoder = NativeQrFrameEncoder) {

    private var frames: List<ByteArray> = emptyList()
    private var symbols: List<QrSymbol> = emptyList()
    private var ecc: SapQrCodec.Ecc? = null
    private var form: SapQrCodec.FrameText? = null
    private var cursor: Int = 0

    /** How many frames are being cycled. */
    val frameCount: Int get() = symbols.size

    /** The symbol to show now, or `null` when nothing is being displayed. */
    fun current(): QrSymbol? = symbols.getOrNull(cursor)

    /** Shows [frames] at level [ecc] for this tick; a changed set is encoded again. Every frame is encoded before
     * anything is committed, so a refusal leaves the previous set on the screen. */
    fun displayFrames(
        frames: List<ByteArray>,
        ecc: SapQrCodec.Ecc,
        form: SapQrCodec.FrameText = SapQrCodec.FrameText.BASE64URL,
    ) {
        if (ecc == this.ecc && form == this.form && sameFrames(frames)) {
            advance()
            return
        }
        if (frames.isEmpty()) {
            clear()
            return
        }
        val encoded = frames.map { encoder.encode(it, ecc, form) } // throws BEFORE anything below is touched
        this.frames = frames.map { it.copyOf() } // the caller may reuse its buffers; the comparison must not drift
        this.symbols = encoded
        this.ecc = ecc
        this.form = form
        this.cursor = 0
    }

    /** Step to the next frame, wrapping after the last. */
    private fun advance() {
        if (symbols.isEmpty()) return
        cursor = (cursor + 1) % symbols.size
    }

    /** Stop displaying: the transfer was answered (its response arrived) or replaced. */
    fun clear() {
        frames = emptyList()
        symbols = emptyList()
        ecc = null
        form = null
        cursor = 0
    }

    private fun sameFrames(other: List<ByteArray>): Boolean =
        frames.size == other.size && frames.indices.all { frames[it].contentEquals(other[it]) }
}
