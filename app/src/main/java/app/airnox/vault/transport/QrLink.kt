package app.airnox.vault.transport

/** The animated-QR driver of one endpoint, between the camera, the screen and the protocol. While it is attached
 * no other driver can take the endpoint's frames. */
interface QrLink {

    /** Bind the shared choreography to this endpoint. Throws if one is already attached. */
    fun attachQr()

    /** Give the seam back. The carousel and any unconsumed scanned frames go with it. */
    fun detachQr()

    /** One choreography tick, to be called on the display's cadence. Returns true when a frame was delivered
     * inbound, which is the signal — and the only one — that the SAP stack itself is worth pumping. */
    fun pumpQr(): Boolean

    /** A frame the camera decoded. Bounded natively, drop-oldest: the newest frames are the ones still shown. */
    fun ingestQr(frame: ByteArray)

    /** The frame set the display should be animating right now, in order; empty when there is nothing to send. */
    fun qrCarousel(): List<ByteArray>

    /** Stop re-showing the current message. */
    fun clearQrCarousel()

    /** The text form a message sealed now goes out in: base64url until the session negotiated compression, base45
     * from then on. A pairing never moves off base64url. */
    fun qrFrameText(): SapQrCodec.FrameText = SapQrCodec.FrameText.BASE64URL
}
