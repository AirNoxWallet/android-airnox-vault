package app.airnox.vault.transport

/** The card's per-command timing trace, for debug builds: per command its header and sizes, the status word
 * answered, this app's time on it and the gap since the answer before, in microseconds. Never a payload byte. */
class NfcApduTrace(private val nanos: () -> Long, private val log: (String) -> Unit) {
    private var lastAnswered = 0L // 0: no command yet
    private var folded = 0
    private var foldedMicros = 0L
    private var slowestMicros = 0L
    private var foldedGaps = 0L

    /** The moment a command arrived, for [answered]. */
    fun arrived(): Long = nanos()

    /** Trace [capdu] answered with [rapdu], which arrived at [arrivedAt] (from [arrived]). */
    @Synchronized
    fun answered(arrivedAt: Long, capdu: ByteArray, rapdu: ByteArray) {
        val now = nanos()
        val micros = (now - arrivedAt) / 1000
        val gap = if (lastAnswered == 0L) 0L else (arrivedAt - lastAnswered) / 1000
        lastAnswered = now
        if (isEmptyGet(capdu, rapdu)) {
            folded++
            foldedMicros += micros
            foldedGaps += gap
            if (micros > slowestMicros) slowestMicros = micros
            if (folded >= FOLD_LIMIT) flushFold()
            return
        }
        flushFold()
        log(describe(capdu, rapdu, micros, gap))
    }

    /** A line of its own ([what]: a deactivation, a drive turn), after the run of empty GETs before it. */
    @Synchronized
    fun event(what: String) {
        flushFold()
        log(what)
    }

    private fun flushFold() {
        if (folded == 0) return
        log("$folded empty GETs: $foldedMicros us on the card, slowest $slowestMicros us, $foldedGaps us between them")
        folded = 0
        foldedMicros = 0
        slowestMicros = 0
        foldedGaps = 0
    }

    companion object {
        /** Empty GETs in one folded line: about ten seconds of the desktop's 40 ms poll. */
        const val FOLD_LIMIT = 250

        private const val HEADER_BYTES = 5 // CLA INS P1 P2 and the fifth byte: Lc when a body follows, else Le

        /** The command half: "WRITE p1=05 p2=04 lc=212"; a GET's fifth byte is Le, never read as an Lc. */
        fun describeCommand(capdu: ByteArray): String {
            if (capdu.size < 4) return "short command, ${capdu.size} B"
            val lc = if (capdu.size > HEADER_BYTES) capdu[4].toInt() and 0xFF else 0
            return "${nameOf(capdu)} p1=${hex(capdu[2])} p2=${hex(capdu[3])} lc=$lc"
        }

        /** One whole line: the command, then the answer's status word, body size, time and gap. */
        fun describe(capdu: ByteArray, rapdu: ByteArray, micros: Long, gap: Long): String {
            val answer = if (rapdu.size >= 2) {
                "SW ${hex(rapdu[rapdu.size - 2])}${hex(rapdu[rapdu.size - 1])} +${rapdu.size - 2} B"
            } else {
                "no SW, ${rapdu.size} B"
            }
            val gapPart = if (gap > 0) ", gap $gap us" else ""
            return "${describeCommand(capdu)} -> $answer in $micros us$gapPart"
        }

        private fun isEmptyGet(capdu: ByteArray, rapdu: ByteArray): Boolean =
            capdu.size >= 2 && capdu[0] == CLA_LINK && capdu[1] == INS_GET &&
                rapdu.size == 2 && rapdu[0] == 0x90.toByte() && rapdu[1] == 0x00.toByte()

        private fun nameOf(capdu: ByteArray): String = when {
            capdu[0] == 0x00.toByte() && capdu[1] == 0xA4.toByte() -> "SELECT"
            capdu[0] == CLA_LINK && capdu[1] == INS_WRITE -> "WRITE"
            capdu[0] == CLA_LINK && capdu[1] == INS_GET -> "GET"
            capdu[0] == CLA_LINK && capdu[1] == INS_OPEN -> "OPEN"
            else -> "CLA ${hex(capdu[0])} INS ${hex(capdu[1])}"
        }

        private fun hex(b: Byte): String = "%02X".format(b.toInt() and 0xFF)

        // The link's command codes; a trace names them, nothing parses by them.
        private const val CLA_LINK: Byte = 0x80.toByte()
        private const val INS_WRITE: Byte = 0x01
        private const val INS_GET: Byte = 0x02
        private const val INS_OPEN: Byte = 0x03
    }
}

/** The main thread's slow messages, for debug builds: fed the main looper's dispatch lines
 * (`Looper.setMessageLogging`), it reports each message that ran at least [thresholdMicros], naming its handler,
 * so a late HCE answer can be told from a busy main thread. One thread only: the looper's. */
class SlowDispatchWatch(
    private val nanos: () -> Long,
    private val thresholdMicros: Long,
    private val log: (String) -> Unit,
) {
    private var started = 0L
    private var what: String? = null

    /** One line the looper printed. */
    fun onLine(line: String) {
        when {
            line.startsWith(DISPATCHING) -> {
                started = nanos()
                what = line.removePrefix(DISPATCHING).trim()
            }
            line.startsWith(FINISHED) -> {
                val name = what ?: return
                what = null
                val micros = (nanos() - started) / 1000
                if (micros >= thresholdMicros) log("main thread: one message ran $micros us: $name")
            }
        }
    }

    private companion object {
        const val DISPATCHING = ">>>>> Dispatching to"
        const val FINISHED = "<<<<< Finished to"
    }
}
