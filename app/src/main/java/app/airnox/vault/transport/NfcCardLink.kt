package app.airnox.vault.transport

import app.airnox.vault.device.NfcCardPort
import app.airnox.vault.device.NfcOpen
import app.airnox.vault.device.SessionParams

/** The phone's half of the NFC link over a frame queue of its own, in the native library. It numbers its links,
 * and a frame moved with an old link's number is dropped. An OPEN for no known desktop gets a decoy hint; no
 * static crosses. */
class NfcCardLink private constructor(@Volatile private var handle: Long) : NfcCardPort, AutoCloseable {

    override fun respond(capdu: ByteArray): ByteArray = nativeRespond(live(), capdu)

    override fun takeOpen(): NfcOpen? {
        val b = nativeTakeOpen(live()) ?: return null
        val generation = ((b[0].toInt() and 0xFF) shl 24) or ((b[1].toInt() and 0xFF) shl 16) or
            ((b[2].toInt() and 0xFF) shl 8) or (b[3].toInt() and 0xFF)
        val challengeAt = 5 + STATIC_SIZE
        val requestAt = challengeAt + CHALLENGE_SIZE
        return NfcOpen(
            generation, b.copyOfRange(5, challengeAt), answeredStatic = b[4].toInt() == 1,
            challenge = b.copyOfRange(challengeAt, requestAt), request = b.copyOfRange(requestAt, b.size),
        )
    }

    override fun takeInbound(generation: Int): ByteArray? = nativeTakeInbound(live(), generation)

    override fun queueOutbound(generation: Int, frame: ByteArray): Boolean =
        nativeQueueOutbound(live(), generation, frame)

    override fun setRoster(phoneStatic: ByteArray?, paired: List<ByteArray>) =
        nativeSetRoster(live(), phoneStatic, paired.toTypedArray())

    override fun retire(generation: Int, sw: Int): Boolean = nativeRetire(live(), generation, sw)

    override fun selected(): ByteArray = nativeSelected(live())

    override fun requestNames(request: ByteArray, challenge: ByteArray, token: ByteArray, pk: ByteArray): Boolean =
        nativeRequestNames(request, challenge, token, pk)

    override fun refusePairing(generation: Int): Boolean = nativeRefusePairing(live(), generation)

    /** This link's native handle, for tests. Not public: a raw handle never leaves the module. */
    internal fun nativeHandle(): Long = live()

    override fun close() {
        val h = handle
        handle = 0
        if (h != 0L) nativeClose(h)
    }

    private fun live(): Long = handle.also { check(it != 0L) { "NfcCardLink is closed" } }

    companion object {
        init {
            System.loadLibrary("airnox_vault")
        }

        /** The payload of every frame this phone sends: the same on every reader. */
        val FRAME_PAYLOAD: Int by lazy { nativeFramePayload() }

        /** The largest frame payload a reader may write, what the phone admits. */
        val INBOUND_FRAME_PAYLOAD: Int by lazy { nativeInboundFramePayload() }

        /** The app's AID, the one the service's AID group registers. */
        val AID: ByteArray by lazy { nativeAid() }

        /** Frames a reader may write ahead of the phone: two of the largest messages, so only a runaway reader meets it. */
        val INBOUND_CAP: Int by lazy {
            2 * ((SessionParams.MAX_MESSAGE_SIZE + INBOUND_FRAME_PAYLOAD - 1) / INBOUND_FRAME_PAYLOAD)
        }

        private const val STATIC_SIZE = 32
        private const val CHALLENGE_SIZE = 16

        fun create(inboundCap: Int = INBOUND_CAP): NfcCardLink = NfcCardLink(nativeCreate(inboundCap))

        @JvmStatic private external fun nativeFramePayload(): Int
        @JvmStatic private external fun nativeInboundFramePayload(): Int
        @JvmStatic private external fun nativeAid(): ByteArray
        @JvmStatic private external fun nativeCreate(inboundCap: Int): Long
        @JvmStatic private external fun nativeClose(handle: Long)
        @JvmStatic private external fun nativeSetRoster(handle: Long, phoneStatic: ByteArray?, paired: Array<ByteArray>)
        @JvmStatic private external fun nativeRespond(handle: Long, capdu: ByteArray): ByteArray
        @JvmStatic private external fun nativeTakeOpen(handle: Long): ByteArray?
        @JvmStatic private external fun nativeTakeInbound(handle: Long, generation: Int): ByteArray?
        @JvmStatic private external fun nativeQueueOutbound(handle: Long, generation: Int, frame: ByteArray): Boolean
        @JvmStatic private external fun nativeRetire(handle: Long, generation: Int, sw: Int): Boolean
        @JvmStatic private external fun nativeSelected(handle: Long): ByteArray
        @JvmStatic private external fun nativeRequestNames(
            request: ByteArray,
            challenge: ByteArray,
            token: ByteArray,
            pk: ByteArray,
        ): Boolean
        @JvmStatic private external fun nativeRefusePairing(handle: Long, generation: Int): Boolean
    }
}
