package app.airnox.vault.transport

/** The animated QR's codec: one protocol frame to and from one QR symbol. [maxFramePayload] is the largest payload
 * that fits one symbol. It is not a trust boundary: a frame carries only ciphertext or a public handshake. */
object SapQrCodec {
    init {
        System.loadLibrary("airnox_vault")
    }

    /** QR error-correction level — the recovery budget of a lossy optical link. */
    enum class Ecc(val code: Int) {
        L(0),
        M(1),
        Q(2),
        H(3),
    }

    /** The text a frame becomes: base64url in a byte-mode symbol, or base45 (RFC 9285) in an alphanumeric one,
     * which needs a smaller symbol. Base45 only once the session negotiated compression. */
    enum class FrameText { BASE64URL, BASE45 }

    /** The 14 bytes every frame carries before its payload. */
    const val FRAME_HEADER_SIZE = 14

    /** The largest chunker `maxFramePayload` whose whole base64url'd layer-1 frame still fits one symbol at [ecc]
     * — i.e. the by-construction sizing bound described above. */
    fun maxFramePayload(ecc: Ecc): Int = nativeMaxFramePayload(ecc.code)

    /** Render one layer-1 frame as a QR symbol at [ecc]. */
    fun encodeFrame(frame: ByteArray, ecc: Ecc, form: FrameText = FrameText.BASE64URL): QrSymbol {
        requireWholeFrame(frame)
        return nativeEncodeFrame(frame, ecc.code, form == FrameText.BASE45)
    }

    /** Renders PLAIN TEXT as one QR symbol, the display half of the host card's raw-text branch: the hello URI the
     * phone shows in answer to a card. */
    fun encodeText(text: String, ecc: Ecc): QrSymbol {
        require(text.isNotEmpty()) { "a text symbol must carry text" }
        require(text.all { it.code in 0x21..0x7e }) {
            "a text symbol carries printable no-space ASCII only (the routing-URI language)"
        }
        return nativeEncodeText(text, ecc.code)
    }

    /** Refuse to render something that is not a frame. The DECODE side deliberately keeps no such floor: what a
     * camera catches is hostile input, and it is structurally validated one layer up. */
    internal fun requireWholeFrame(frame: ByteArray) =
        require(frame.size >= FRAME_HEADER_SIZE) {
            "a layer-1 frame is at least $FRAME_HEADER_SIZE bytes (header), got ${frame.size}"
        }

    /** Reads one frame out of a captured luminance plane: [luminance] is a direct buffer read in place,
     * [rowStride] the camera's row pitch, [pixStride] the sample step, [rotationDegrees] the turn to upright. What
     * the lens saw is hostile and lossy. */
    fun decodeFrameImage(
        luminance: java.nio.ByteBuffer,
        width: Int,
        height: Int,
        rowStride: Int = width,
        pixStride: Int = 1,
        rotationDegrees: Int = 0,
    ): QrRead {
        require(luminance.isDirect) { "luminance must be a direct ByteBuffer" }
        require(luminance.position() == 0 && luminance.limit() == luminance.capacity()) {
            "the whole buffer must be the plane: position=${luminance.position()}, " +
                "limit=${luminance.limit()}, capacity=${luminance.capacity()}"
        }
        return nativeDecodeFrameImage(luminance, width, height, rowStride, pixStride, rotationDegrees)
    }

    /** Whether [frame] is one well-formed SAP frame: its header consistent and its CRC right, as the core decodes
     * it. Never throws, whatever the bytes. */
    fun isSapFrame(frame: ByteArray): Boolean = nativeIsSapFrame(frame)

    /** Assemble the matrix native code produced. */
    @JvmStatic
    @JvmName("symbolFromNative")
    internal fun symbolFromNative(size: Int, modules: ByteArray): QrSymbol = QrSymbol(size, modules)

    /** Assemble the read outcome native code produced. */
    @JvmStatic
    @JvmName("readFromNative")
    internal fun readFromNative(code: Int, bytes: ByteArray?, symbol: ByteArray?): QrRead = when (code) {
        0 -> QrRead.NoSymbol
        // The raw symbol content rides up so the host-card parser can see it (QrRead.NotAFrame's note).
        // ISO-8859-1 maps every byte to the char of the same value, so nothing is reinterpreted on the way.
        1 -> QrRead.NotAFrame(
            String(requireNotNull(bytes) { "a non-frame read must carry its text" }, Charsets.ISO_8859_1),
        )
        2 -> QrRead.Frame(
            requireNotNull(bytes) { "a decoded frame must carry its bytes" },
            String(requireNotNull(symbol) { "a decoded frame must carry its symbol's text" }, Charsets.ISO_8859_1),
        )
        else -> throw IllegalStateException("unknown QR read outcome $code")
    }

    // @JvmStatic so JNI resolves them as STATIC methods — the C++ side takes a jclass and upcalls the
    // factory on it. An instance method would hand it the singleton object instead, and the factory lookup
    // would fail at runtime.
    @JvmStatic private external fun nativeMaxFramePayload(ecc: Int): Int

    @JvmStatic private external fun nativeEncodeFrame(frame: ByteArray, ecc: Int, base45: Boolean): QrSymbol

    @JvmStatic private external fun nativeEncodeText(text: String, ecc: Int): QrSymbol

    @JvmStatic private external fun nativeIsSapFrame(frame: ByteArray): Boolean

    @JvmStatic private external fun nativeDecodeFrameImage(
        luminance: java.nio.ByteBuffer,
        width: Int,
        height: Int,
        rowStride: Int,
        pixStride: Int,
        rotationDegrees: Int,
    ): QrRead
}
