package app.airnox.vault.transport

/** How one layer-1 frame becomes a QR symbol. An interface only so the carousel's cycling policy can be exercised
 * off-device: the real encoder is native, so without this seam every carousel test would need an emulator. */
fun interface QrFrameEncoder {
    fun encode(frame: ByteArray, ecc: SapQrCodec.Ecc, form: SapQrCodec.FrameText): QrSymbol
}

/** The production encoder: the native library's, through [SapQrCodec]. */
object NativeQrFrameEncoder : QrFrameEncoder {
    override fun encode(frame: ByteArray, ecc: SapQrCodec.Ecc, form: SapQrCodec.FrameText): QrSymbol =
        SapQrCodec.encodeFrame(frame, ecc, form)
}
