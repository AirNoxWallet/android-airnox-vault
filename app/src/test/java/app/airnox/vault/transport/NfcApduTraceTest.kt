package app.airnox.vault.transport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The card's command trace and the main thread's slow-message watch: their words, times and folding. */
class NfcApduTraceTest {

    private var now = 0L
    private val lines = mutableListOf<String>()
    private val trace = NfcApduTrace({ now }) { lines += it }

    private fun bytes(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }
    private val ok = bytes(0x90, 0x00)
    private val get = bytes(0x80, 0x02, 0x00, 0x07, 0x00)

    /** One command that arrives at [at] us and is answered [took] us later. */
    private fun command(capdu: ByteArray, rapdu: ByteArray, at: Long, took: Long) {
        now = at * 1000
        val arrived = trace.arrived()
        now = (at + took) * 1000
        trace.answered(arrived, capdu, rapdu)
    }

    @Test
    fun `a command is said by its header and sizes, a GET's fifth byte never as an Lc`() {
        val write = bytes(0x80, 0x01, 0x05, 0x04, 0x03, 1, 2, 3)
        assertEquals("WRITE p1=05 p2=04 lc=3", NfcApduTrace.describeCommand(write))
        assertEquals("GET p1=00 p2=07 lc=0", NfcApduTrace.describeCommand(get))
        assertEquals("GET p1=00 p2=07 lc=0", NfcApduTrace.describeCommand(bytes(0x80, 0x02, 0x00, 0x07, 0xF0)))
        assertEquals("OPEN p1=00 p2=00 lc=40", NfcApduTrace.describeCommand(bytes(0x80, 0x03, 0, 0, 0x28, 1, 0)))
        val select = bytes(0x00, 0xA4, 0x04, 0x00, 0x02, 0xF0, 0x41)
        assertEquals("SELECT p1=04 p2=00 lc=2", NfcApduTrace.describeCommand(select))
        assertEquals("CLA 80 INS 7F p1=01 p2=02 lc=0", NfcApduTrace.describeCommand(bytes(0x80, 0x7F, 0x01, 0x02)))
        assertEquals("CLA 00 INS 01 p1=00 p2=00 lc=0", NfcApduTrace.describeCommand(bytes(0x00, 0x01, 0x00, 0x00)))
        assertEquals("short command, 2 B", NfcApduTrace.describeCommand(bytes(0x80, 0x01)))
    }

    @Test
    fun `an answer is said by its status word and body size, never a byte of either body`() {
        val write = bytes(0x80, 0x01, 0x05, 0x04, 0x03, 0xAA, 0xBB, 0xCC)
        val frame = ByteArray(218).also { it[216] = 0x90.toByte(); it[217] = 0 }
        assertEquals(
            "WRITE p1=05 p2=04 lc=3 -> SW 9000 +216 B in 812 us, gap 40123 us",
            NfcApduTrace.describe(write, frame, 812, 40123),
        )
        val refused = bytes(0x6A, 0x86)
        assertEquals("WRITE p1=05 p2=04 lc=3 -> SW 6A86 +0 B in 90 us", NfcApduTrace.describe(write, refused, 90, 0))
        assertEquals("WRITE p1=05 p2=04 lc=3 -> no SW, 1 B in 5 us", NfcApduTrace.describe(write, bytes(0x90), 5, 0))
        assertTrue(lines.isEmpty())
    }

    @Test
    fun `the time is the app's own and the gap runs from the answer before`() {
        val select = bytes(0x00, 0xA4, 0x04, 0x00, 0x02, 0xF0, 0x41)
        command(select, ok, at = 1000, took = 250)
        command(bytes(0x80, 0x01, 0x01, 0x00, 0x01, 0x55), ok, at = 3000, took = 1200)
        assertEquals(
            listOf(
                "SELECT p1=04 p2=00 lc=2 -> SW 9000 +0 B in 250 us",
                "WRITE p1=01 p2=00 lc=1 -> SW 9000 +0 B in 1200 us, gap 1750 us",
            ),
            lines,
        )
    }

    @Test
    fun `an idle poll folds into one line, written before the next other command or event`() {
        command(get, ok, at = 1000, took = 10)
        command(get, ok, at = 41000, took = 30)
        command(get, ok, at = 81000, took = 20)
        assertTrue(lines.isEmpty()) // held until something else happens
        // A GET that brings a frame, or answers anything but 9000, is not idle: the run first, then it.
        val frame = ByteArray(12).also { it[10] = 0x90.toByte() }
        command(get, frame, at = 121000, took = 900)
        assertEquals("3 empty GETs: 60 us on the card, slowest 30 us, 79960 us between them", lines[0])
        assertEquals("GET p1=00 p2=07 lc=0 -> SW 9000 +10 B in 900 us, gap 39980 us", lines[1])
        command(get, bytes(0x6A, 0x86), at = 160000, took = 5)
        assertEquals(3, lines.size)
        lines.clear()

        command(get, ok, at = 200000, took = 7)
        trace.event("deactivated: link loss")
        trace.event("deactivated: deselected")
        assertEquals(
            listOf(
                "1 empty GETs: 7 us on the card, slowest 7 us, 39995 us between them",
                "deactivated: link loss",
                "deactivated: deselected",
            ),
            lines,
        )
    }

    @Test
    fun `a long idle stretch is written every fold limit`() {
        repeat(NfcApduTrace.FOLD_LIMIT) { command(get, ok, at = 1000L + it * 40, took = 1) }
        assertEquals(1, lines.size)
        assertTrue(lines[0].startsWith("${NfcApduTrace.FOLD_LIMIT} empty GETs: "))
        command(get, ok, at = 100000, took = 1)
        assertEquals(1, lines.size)
    }

    @Test
    fun `the main thread watch names each message that ran past its threshold`() {
        val said = mutableListOf<String>()
        val watch = SlowDispatchWatch({ now }, thresholdMicros = 50_000) { said += it }
        now = 0
        watch.onLine(">>>>> Dispatching to Handler (android.os.Handler) {1} null: 0")
        now = 49_999_000
        watch.onLine("<<<<< Finished to Handler (android.os.Handler) {1} null")
        assertTrue(said.isEmpty())
        watch.onLine(">>>>> Dispatching to Handler (android.view.Choreographer\$FrameHandler) {2} null: 0")
        now += 50_000_000
        watch.onLine("<<<<< Finished to Handler (android.view.Choreographer\$FrameHandler) {2} null")
        assertEquals(
            listOf(
                "main thread: one message ran 50000 us: Handler (android.view.Choreographer\$FrameHandler) {2} null: 0",
            ),
            said,
        )
        // A finish with no dispatch before it (the watch installed mid-message) says nothing.
        now += 90_000_000
        watch.onLine("<<<<< Finished to Handler (android.os.Handler) {3} null")
        assertEquals(1, said.size)
    }
}
