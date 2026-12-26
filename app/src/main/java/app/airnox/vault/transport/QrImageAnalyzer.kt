package app.airnox.vault.transport

import android.graphics.ImageFormat
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import java.nio.ByteBuffer

/** Where decoded frames go. Called on the analyzer's executor thread, never on the main thread. `SapSessionDriver`
 * is single-owner and not thread-safe, and the manager may close it — nulling the native handle — while a camera
 * frame is already in flight, so the next call would reach a zeroed handle from the CameraX executor. */
fun interface QrFrameSink {
    fun onFrame(frame: ByteArray)
}

/** The plane-decoding step, as a seam. */
fun interface QrPlaneDecoder {
    fun decode(
        luminance: ByteBuffer,
        width: Int,
        height: Int,
        rowStride: Int,
        pixStride: Int,
        rotationDegrees: Int,
    ): QrRead
}

object NativeQrPlaneDecoder : QrPlaneDecoder {
    override fun decode(
        luminance: ByteBuffer,
        width: Int,
        height: Int,
        rowStride: Int,
        pixStride: Int,
        rotationDegrees: Int,
    ): QrRead = SapQrCodec.decodeFrameImage(luminance, width, height, rowStride, pixStride, rotationDegrees)
}

/** What one tick of scanning did: the camera frames [analyzed], those [decoded] into a protocol frame, and those
 * [delivered]. [lastFrameBytes] is the size of the last delivered frame. */
data class QrScanStats(
    val analyzed: Int = 0,
    val decoded: Int = 0,
    val delivered: Int = 0,
    val lastFrameBytes: Int = 0,
    // Per-message progress: DISTINCT frame indices seen of the current transfer's total (the frame header's
    // count). Re-scans of an already-seen index do not advance [received], so this is the honest n-of-total
    // for the message being scanned; it resets when a new transfer id appears or the turn restarts.
    val received: Int = 0,
    val total: Int = 0,
    // Symbols that were read but are not protocol frames: a poster, a Wi-Fi code, the wrong window. Holding the phone
    // still does not fix those, so the screen has to say it.
    val foreign: Int = 0,
)

/** Turns camera frames into SAP frames, the CameraX analyzer half of the optical channel. */
class QrImageAnalyzer(
    private val sink: QrFrameSink,
    private val onStats: (QrScanStats) -> Unit = {},
    private val onError: (Throwable) -> Unit = {},
    private val decoder: QrPlaneDecoder = NativeQrPlaneDecoder,
    // What a decoded symbol that is not a frame said, for the host-card parser, which owns every validity decision.
    // Repeats are suppressed as for frames.
    private val onText: (String) -> Unit = {},
    // Whether decoded bytes are a frame this screen takes. One that is not goes the way of a non-frame symbol, as the
    // text it spelled: an address is base64url too, and a screen with no link wants the address. Analyzer thread.
    private val isFrame: (ByteArray) -> Boolean = { true },
) : ImageAnalysis.Analyzer {

    // The current message's progress (distinct indices). Touched only on the analyzer thread.
    private var progressTransferId: Int? = null
    private val progressIndices = HashSet<Int>()
    private var progressCount = 0

    private var stats = QrScanStats()

    // Written on the analyzer thread, cleared from whichever thread owns the turn.
    @Volatile
    private var lastDelivered: ByteArray? = null

    // The text sibling of [lastDelivered], with one extra rule mirrored from the desktop's scanner: a FRAME decode
    // moves the text baseline, so a card re-shown after SAP frames re-delivers even though it equals the last text
    // this analyzer saw.
    @Volatile
    private var lastText: String? = null

    /** NOTHING MAY ESCAPE THIS METHOD. */
    override fun analyze(image: ImageProxy) {
        try {
            if (failed) return
            val read = decode(image).let { raw ->
                if (raw is QrRead.Frame && !isFrame(raw.bytes)) QrRead.NotAFrame(raw.text) else raw
            }
            stats = stats.copy(analyzed = stats.analyzed + 1)
            if (read is QrRead.NotAFrame) {
                // Counted, not logged: this arrives at camera cadence, and the caller decides when a run of
                // them is worth telling the user about (see QrScanProgress).
                stats = stats.copy(foreign = stats.foreign + 1)
                // Empty text is skipped (a symbol carrying "" routes nothing anywhere), and the FRAME
                // baseline is deliberately left alone — both exactly as the desktop's scanner does it.
                if (read.text.isNotEmpty() && read.text != lastText) {
                    lastText = read.text
                    onText(read.text)
                }
            }
            if (read is QrRead.Frame) {
                val frame = read.bytes
                stats = stats.copy(decoded = stats.decoded + 1)
                stats = trackProgress(frame, stats)
                lastText = null // a frame was seen — the next text is not "again" (see [lastText])
                if (!frame.contentEquals(lastDelivered)) {
                    lastDelivered = frame
                    stats = stats.copy(delivered = stats.delivered + 1, lastFrameBytes = frame.size)
                    sink.onFrame(frame)
                }
            }
            onStats(stats)
        } catch (t: Throwable) {
            // Terminal, not per-frame: everything reaching here is a wiring or downstream defect that the
            // next frame would hit identically, so retrying would report it thirty times a second.
            failed = true
            onError(t)
        } finally {
            image.close()
        }
    }

    /** True once a frame failed in a way that will repeat; the analyzer stops decoding. See [analyze]. */
    var failed: Boolean = false
        private set

    /** Start a new scanning turn: forget the last delivered frame and zero the counters. When the turn flips —
     * this side displays, then goes back to scanning — the peer may legitimately re-send a frame this analyzer
     * already saw, and it must not be swallowed because of what happened before the flip. */
    private fun trackProgress(frame: ByteArray, current: QrScanStats): QrScanStats {
        // SAP L1 frame header (14 bytes, big-endian): transferId u32 | index u16 | count u16 | size u16 | crc32.
        if (frame.size < 8) return current
        val transferId = ((frame[0].toInt() and 0xFF) shl 24) or ((frame[1].toInt() and 0xFF) shl 16) or
            ((frame[2].toInt() and 0xFF) shl 8) or (frame[3].toInt() and 0xFF)
        val index = ((frame[4].toInt() and 0xFF) shl 8) or (frame[5].toInt() and 0xFF)
        val count = ((frame[6].toInt() and 0xFF) shl 8) or (frame[7].toInt() and 0xFF)
        if (progressTransferId != transferId) {
            progressTransferId = transferId
            progressIndices.clear()
            progressCount = count
        }
        progressIndices.add(index)
        return current.copy(received = progressIndices.size, total = progressCount)
    }

    fun resetForNewTurn() {
        lastDelivered = null
        lastText = null
        stats = QrScanStats()
        progressTransferId = null
        progressIndices.clear()
        progressCount = 0
    }

    private fun decode(image: ImageProxy): QrRead {
        if (image.format != ImageFormat.YUV_420_888) {
            // A configuration error, not a bad frame: the analysis use case is built with this format, so
            // anything else means the binding changed and every frame from now on would be misread. Loud
            // (terminal + reported, see [analyze]) rather than skipped, and not fatal to the process.
            throw IllegalStateException(
                "QR analysis needs YUV_420_888 (its first plane is the luminance the decoder reads), got " +
                    "format ${image.format}"
            )
        }
        val plane = image.planes[0]
        return decoder.decode(
            plane.buffer.forDecoding(),
            width = image.width,
            height = image.height,
            rowStride = plane.rowStride,
            pixStride = plane.pixelStride,
            rotationDegrees = image.imageInfo.rotationDegrees,
        )
    }

    private companion object {
        /** [SapQrCodec.decodeFrameImage] REQUIRES a direct buffer positioned at zero with its limit at capacity,
         * and CameraX promises nothing about a plane buffer's position — so hand it a duplicate that is cleared
         * rather than the camera's own. */
        fun ByteBuffer.forDecoding(): ByteBuffer = duplicate().apply {
            clear() // position = 0, limit = capacity
        }
    }
}
