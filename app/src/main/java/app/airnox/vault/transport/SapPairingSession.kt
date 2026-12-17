package app.airnox.vault.transport

/** A pairing session: the responder's endpoint on the device's real identity. The private key is loaded inside
 * native code, kept in secure memory and zeroed on [close]; it never crosses into Kotlin. */
class SapPairingSession private constructor(@Volatile private var handle: Long) : AutoCloseable, QrLink {

    /** The pairing role. The device is always [RESPONDER]; [INITIATOR] is the desktop. */
    enum class Role(val code: Int) { INITIATOR(0), RESPONDER(1) }

    /** The transport the handshake binds; both peers must agree on it. */
    enum class Transport(val code: Int) {
        LOOPBACK(0), BLE(1), QR(2), NFC(4);

        companion object {
            /** The transport for a wire/record code, or a NAMED failure. */
            fun fromCode(code: Int): Transport = entries.firstOrNull { it.code == code }
                ?: throw IllegalArgumentException("unknown transport code $code")
        }
    }

    /** The handshake phase (the native library's values, by ordinal). */
    enum class Phase {
        IDLE, AWAITING_INIT, AWAITING_ACCEPT, AWAITING_CONFIRM, AWAITING_USER_CONFIRM, PAIRED, FAILED;

        companion object {
            fun fromNative(code: Int): Phase {
                require(code in entries.indices) { "unknown phase ordinal $code" }
                return entries[code]
            }
        }
    }

    /** Push one link-received frame for the endpoint to consume on the next [pump]. */
    fun deliverInbound(frame: ByteArray) = nativeDeliverInbound(handle, frame)

    /** Take the next frame to transmit over the link, or null when none is queued. */
    fun takeOutbound(): ByteArray? = nativeTakeOutbound(handle)

    /** Consume every queued inbound message and advance the handshake; returns the number consumed. */
    fun pump(): Int = nativePump(handle)

    /** The transport's inbound queue depth, which the BLE driver reads to refuse a write when the queue is backed
     * up. */
    fun inboundSize(): Int = nativeInboundSize(handle)

    /** The current handshake phase. */
    fun phase(): Phase = Phase.fromNative(nativePhase(handle))

    /** Why the handshake failed, in [Phase.FAILED]: a code mismatch can be an attack and the user must be told so;
     * a rejection is their own decision. */
    fun error(): Error = Error.fromNative(nativeError(handle))

    /** Why a pairing failed (the native library's values, by ordinal). */
    enum class Error {
        /** No failure — the handshake has not failed. */
        NONE,

        /** A PAIR_* message the XX layer could not read. */
        MALFORMED,

        /** The peer's revealed contribution did not open its commitment — an ACTIVE MITM was detected. */
        COMMITMENT_MISMATCH,

        /** The user reported that the two screens showed different codes. */
        USER_REJECTED,

        /** The desktop that answered is not the one whose card this phone scanned: its key is another. */
        CARD_MISMATCH;

        companion object {
            fun fromNative(code: Int): Error {
                require(code in entries.indices) { "unknown pairing error ordinal $code" }
                return entries[code]
            }
        }
    }

    /** The SAS both screens display to compare. Valid in [Phase.AWAITING_USER_CONFIRM] / [Phase.PAIRED]. */
    fun sas(): String = nativeSas(handle)

    /** The user confirmed the SAS matched (-> [Phase.PAIRED]). Valid only in [Phase.AWAITING_USER_CONFIRM]. */
    fun confirm() = nativeConfirm(handle)

    /** The user reported a SAS mismatch (-> [Phase.FAILED]). Valid only in [Phase.AWAITING_USER_CONFIRM]. */
    fun reject() = nativeReject(handle)

    /** The verified 32-byte peer static to pin (the authorization key). Valid only in [Phase.PAIRED]. */
    fun peerStatic(): ByteArray = nativePeerStatic(handle)

    /** This session's native handle, for tests. Not public: a raw handle never leaves the module. */
    internal fun nativeHandle(): Long = handle

    /** Close the session, zeroizing the endpoint's private. Idempotent. */
    override fun close() {
        val h = handle
        handle = 0
        if (h != 0L) nativeClose(h)
    }

    // ── The animated-QR driver (QrLink) ──────────────────────────────────────────────────────────────────
    // Delegates to the native library; see QrLink for what each call means and what attaching takes
    // over. Nothing here interprets frames — that is the SAP stack's job on the other side of the queue.

    override fun attachQr() = nativeQrAttach(handle)

    override fun detachQr() = nativeQrDetach(handle)

    override fun pumpQr(): Boolean = nativeQrPump(handle)

    override fun ingestQr(frame: ByteArray) = nativeQrIngest(handle, frame)

    override fun qrCarousel(): List<ByteArray> = nativeQrCarousel(handle).asList()

    override fun clearQrCarousel() = nativeQrClearCarousel(handle)

    companion object {
        init {
            System.loadLibrary("airnox_vault")
        }

        /** INTERNAL, like its operational sibling: a pairing must be opened through [DeviceCoordinator], which
         * holds the sealed identity frame and never hands it out. */
        internal fun open(
            role: Role,
            appPassword: CharArray,
            sealedIdentity: ByteArray,
            transport: Transport,
            maxFramePayload: Int,
            maxMessageSize: Int,
            card: HostCardUri.HostCard? = null,
        ): SapPairingSession =
            SapPairingSession(
                nativeOpen(
                    role.code, appPassword, sealedIdentity, transport.code, maxFramePayload, maxMessageSize,
                    card?.staticPub, card?.token,
                ),
            )

        @JvmStatic private external fun nativeOpen(
            role: Int,
            appPassword: CharArray,
            sealedIdentity: ByteArray,
            transport: Int,
            maxFramePayload: Int,
            maxMessageSize: Int,
            cardDesktopStatic: ByteArray?,
            cardToken: ByteArray?,
        ): Long

        @JvmStatic private external fun nativeClose(handle: Long)
        @JvmStatic private external fun nativeDeliverInbound(handle: Long, frame: ByteArray)
        @JvmStatic private external fun nativeTakeOutbound(handle: Long): ByteArray?
        @JvmStatic private external fun nativePump(handle: Long): Int
        @JvmStatic private external fun nativeInboundSize(handle: Long): Int
        @JvmStatic private external fun nativePhase(handle: Long): Int
        @JvmStatic private external fun nativeError(handle: Long): Int
        @JvmStatic private external fun nativeSas(handle: Long): String
        @JvmStatic private external fun nativeConfirm(handle: Long)
        @JvmStatic private external fun nativeReject(handle: Long)
        @JvmStatic private external fun nativePeerStatic(handle: Long): ByteArray
        @JvmStatic private external fun nativeQrAttach(handle: Long)
        @JvmStatic private external fun nativeQrDetach(handle: Long)
        @JvmStatic private external fun nativeQrPump(handle: Long): Boolean
        @JvmStatic private external fun nativeQrIngest(handle: Long, frame: ByteArray)
        @JvmStatic private external fun nativeQrCarousel(handle: Long): Array<ByteArray>
        @JvmStatic private external fun nativeQrClearCarousel(handle: Long)
    }
}
