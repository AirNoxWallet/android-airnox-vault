package app.airnox.vault.transport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/** The display half's cycling policy, exercised off-device through the encoder seam. */
class QrCarouselTest {

    /** Counts encodes so a test can prove a re-show did NOT re-encode, and can be made to fail on demand. */
    private class FakeEncoder : QrFrameEncoder {
        var calls = 0

        /** Frames whose first byte is this value refuse — so a test can fail a frame MID-set, not only first. */
        var refuseTag: Int? = null

        val forms = mutableListOf<SapQrCodec.FrameText>()

        override fun encode(frame: ByteArray, ecc: SapQrCodec.Ecc, form: SapQrCodec.FrameText): QrSymbol {
            calls++
            forms += form
            val tag = frame[0].toInt()
            if (tag == refuseTag) throw IllegalArgumentException("frame $tag does not fit $ecc")
            // The frame's first byte becomes the symbol's SIDE, so a test can name which frame is showing.
            return QrSymbol(tag, ByteArray(tag * tag))
        }
    }

    private fun frames(vararg firstBytes: Int) = firstBytes.map { byteArrayOf(it.toByte(), 0x00) }

    /** One driver tick: hand the CURRENT set over again, which is the only way a sweep advances. */
    private fun QrCarousel.tick(set: List<ByteArray>, ecc: SapQrCodec.Ecc = SapQrCodec.Ecc.M) =
        displayFrames(set, ecc)

    /** Which frame is on screen, by the tag [FakeEncoder] baked into the symbol's side. */
    private fun QrCarousel.showing(): Int? = current()?.size

    @Test
    fun `a set is pre-encoded once and then cycles, wrapping after the last`() {
        val encoder = FakeEncoder()
        val carousel = QrCarousel(encoder)
        val set = frames(1, 2, 3)

        carousel.tick(set)

        assertEquals("pre-encoded once per frame, not per sweep", 3, encoder.calls)
        assertEquals(3, carousel.frameCount)
        assertEquals(1, carousel.showing())
        carousel.tick(set)
        assertEquals(2, carousel.showing())
        carousel.tick(set)
        assertEquals(3, carousel.showing())
        carousel.tick(set) // wraps
        assertEquals("cycling does not re-encode", 3, encoder.calls)
        assertEquals("back at the first frame", 1, carousel.showing())
    }

    @Test
    fun `a set is encoded in the form it is handed with, and a new form re-encodes it from frame 0`() {
        val encoder = FakeEncoder()
        val carousel = QrCarousel(encoder)
        val set = frames(1, 2)
        carousel.tick(set)
        carousel.tick(set)
        assertEquals(listOf(SapQrCodec.FrameText.BASE64URL, SapQrCodec.FrameText.BASE64URL), encoder.forms)
        assertEquals(2, carousel.showing())
        carousel.displayFrames(set, SapQrCodec.Ecc.M, SapQrCodec.FrameText.BASE45)
        assertEquals(listOf(SapQrCodec.FrameText.BASE45, SapQrCodec.FrameText.BASE45), encoder.forms.drop(2))
        assertEquals(1, carousel.showing())
        carousel.displayFrames(set, SapQrCodec.Ecc.M, SapQrCodec.FrameText.BASE45)
        assertEquals("the same set and form steps on", 4, encoder.calls)
    }

    @Test
    fun `re-showing the same set STEPS the sweep, neither restarting nor freezing it`() {
        // The driver hands the current set over on EVERY tick, and that tick IS the animation cadence: the core's
        // pump calls this once and does nothing else to the display.
        val encoder = FakeEncoder()
        val carousel = QrCarousel(encoder)
        val set = frames(1, 2, 3)

        carousel.displayFrames(set, SapQrCodec.Ecc.M)
        assertEquals(1, carousel.showing())
        carousel.displayFrames(set, SapQrCodec.Ecc.M)
        assertEquals(2, carousel.showing())
        carousel.displayFrames(set, SapQrCodec.Ecc.M)
        assertEquals(3, carousel.showing())
        carousel.displayFrames(set, SapQrCodec.Ecc.M)

        assertEquals("the sweep wraps and keeps going", 1, carousel.showing())
        assertEquals("and none of that re-encoded", 3, encoder.calls)
    }

    @Test
    fun `a single-frame set keeps showing that frame rather than falling off its own end`() {
        val carousel = QrCarousel(FakeEncoder())
        val only = frames(5)

        carousel.tick(only)
        carousel.tick(only)
        carousel.tick(only)

        assertEquals(5, carousel.showing())
    }

    @Test
    fun `a new set restarts the sweep at its own first frame`() {
        // Carrying the previous message's cursor over would skip that many frames of the new one on the first
        // sweep — and a shorter new set would leave the cursor past its end, blanking the display while
        // frames are queued, which reads exactly like a dead link.
        val carousel = QrCarousel(FakeEncoder())
        val long = frames(1, 2, 3)
        carousel.tick(long)
        carousel.tick(long)
        carousel.tick(long) // parked on the last frame

        carousel.displayFrames(frames(4), SapQrCodec.Ecc.M) // a shorter message replaces it

        assertEquals(1, carousel.frameCount)
        assertEquals("showing the new set's first frame, not nothing", 4, carousel.showing())
    }

    @Test
    fun `a caller reusing its buffers cannot fool the sameness check`() {
        val encoder = FakeEncoder()
        val carousel = QrCarousel(encoder)
        val buffers = frames(1, 2)
        carousel.displayFrames(buffers, SapQrCodec.Ecc.M)

        buffers[0][0] = 0x09 // the driver refilled its own array in place

        carousel.displayFrames(buffers, SapQrCodec.Ecc.M)
        assertEquals("a genuinely different set re-encodes", 4, encoder.calls)
        assertEquals(9, carousel.showing())
    }

    @Test
    fun `a changed level re-encodes even when the frames are identical`() {
        // The level IS the recovery budget: the same bytes at a different ECC are a different symbol.
        val encoder = FakeEncoder()
        val carousel = QrCarousel(encoder)
        carousel.displayFrames(frames(1, 2), SapQrCodec.Ecc.M)

        carousel.displayFrames(frames(1, 2), SapQrCodec.Ecc.H)

        assertEquals(4, encoder.calls)
    }

    @Test
    fun `a refusal mid-set leaves the previous set animating, untouched`() {
        // A transfer already on screen must not be blanked by a set that could not be encoded — the peer would lose
        // the frames it still needs and there is no way to ask for them back.
        val encoder = FakeEncoder()
        val carousel = QrCarousel(encoder)
        val good = frames(1, 2, 3)
        carousel.tick(good)
        carousel.tick(good) // parked on frame 2 of the good set
        encoder.refuseTag = 8

        assertThrows(IllegalArgumentException::class.java) {
            carousel.displayFrames(frames(7, 8, 9), SapQrCodec.Ecc.M)
        }

        assertEquals("still the old set", 3, carousel.frameCount)
        assertEquals("still on the frame it was showing", 2, carousel.showing())
    }

    @Test
    fun `after a refusal the same set is retried, not mistaken for one already showing`() {
        // The sameness cache is what makes a repeated tick cheap; if a refused set were recorded anyway, the driver's
        // next attempt at it would be answered as "already displayed" and the message would never be encoded at all —
        // the display would animate the previous transfer forever while the new one sat in the queue.
        val encoder = FakeEncoder()
        val carousel = QrCarousel(encoder)
        carousel.displayFrames(frames(1), SapQrCodec.Ecc.M)
        encoder.refuseTag = 8
        assertThrows(IllegalArgumentException::class.java) {
            carousel.displayFrames(frames(7, 8), SapQrCodec.Ecc.M)
        }
        val afterRefusal = encoder.calls

        encoder.refuseTag = null // whatever made it refuse is gone (a lower ECC, a resized channel)
        carousel.displayFrames(frames(7, 8), SapQrCodec.Ecc.M)

        assertEquals("the retry actually encoded", afterRefusal + 2, encoder.calls)
        assertEquals(2, carousel.frameCount)
        assertEquals(7, carousel.showing())
    }

    @Test
    fun `an empty set clears the display`() {
        val carousel = QrCarousel(FakeEncoder())
        carousel.displayFrames(frames(1, 2), SapQrCodec.Ecc.M)

        carousel.displayFrames(emptyList(), SapQrCodec.Ecc.M)

        assertEquals(0, carousel.frameCount)
        assertNull(carousel.current())
        carousel.displayFrames(emptyList(), SapQrCodec.Ecc.M) // ticking an empty carousel must not throw
        assertNull(carousel.current())
    }

    @Test
    fun `clear stops the display and a later set starts a fresh sweep`() {
        val carousel = QrCarousel(FakeEncoder())
        val set = frames(1, 2)
        carousel.tick(set)
        carousel.tick(set)

        carousel.clear()
        assertNull(carousel.current())

        carousel.displayFrames(frames(1, 2), SapQrCodec.Ecc.M)
        assertEquals("a cleared carousel restarts at the first frame", 1, carousel.showing())
    }
}
