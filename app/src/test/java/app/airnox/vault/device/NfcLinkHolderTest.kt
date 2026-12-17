package app.airnox.vault.device

import app.airnox.vault.diag.RecordingSteps
import app.airnox.vault.transport.HostCardUri
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout

/** The holder over a card and endpoints that record what reached them: which link gets an endpoint, and what crosses. */
class NfcLinkHolderTest {
    /** A drive loop that never ends fails its case instead of hanging the run. */
    @get:Rule
    val timeout: Timeout = Timeout.seconds(30)


    private class FakeCard : NfcCardPort {
        var generation = 0
        val opens = ArrayDeque<NfcOpen>()
        val inbound = ArrayDeque<ByteArray>() // the current link's, as the card keeps them
        val outbound = mutableListOf<Pair<Int, ByteArray>>()
        var phone: ByteArray? = null
        var paired: List<ByteArray> = emptyList()
        var responds = 0

        fun open(desktop: Int, answered: Boolean) {
            generation++
            inbound.clear()
            retiredSw = 0
            pairingRefused = false
            val sender = byteArrayOf(desktop.toByte())
            opens.addLast(NfcOpen(generation, sender, answered, challenge = byteArrayOf(selections.toByte()), request = sender))
        }

        override fun respond(capdu: ByteArray): ByteArray = byteArrayOf(0x90.toByte(), 0x00).also { responds++ }
        override fun takeOpen(): NfcOpen? = opens.removeLastOrNull().also { opens.clear() }
        override fun takeInbound(generation: Int): ByteArray? =
            if (generation == this.generation) inbound.removeFirstOrNull() else null
        override fun queueOutbound(generation: Int, frame: ByteArray): Boolean =
            (generation == this.generation).also { if (it) outbound += generation to frame }
        override fun setRoster(phoneStatic: ByteArray?, paired: List<ByteArray>) {
            phone = phoneStatic
            this.paired = paired
        }
        var selections = 0
        override fun selected(): ByteArray = ByteArray(16) { (++selections).toByte() }

        /** The request names the card whose pk it carries (the sender's static here), under the challenge it came with. */
        override fun requestNames(request: ByteArray, challenge: ByteArray, token: ByteArray, pk: ByteArray): Boolean =
            request.contentEquals(pk) && token.contentEquals(TOKEN)
        val retiredWith = mutableListOf<Pair<Int, Int>>() // (link, status word) of every retirement that took
        var retiredSw = 0 // the current link's word once retired; 0: not retired
        var pairingRefused = false
        override fun retire(generation: Int, sw: Int): Boolean = (generation == this.generation).also {
            if (it) {
                retiredWith += generation to sw
                retiredSw = sw
            }
        }
        val refusedPairings = mutableListOf<Int>() // the links whose pairing the card was told to refuse
        override fun refusePairing(generation: Int): Boolean = (generation == this.generation).also {
            if (it) {
                refusedPairings += generation
                pairingRefused = true
            }
        }

        /** The word a GET presenting the current link's id meets, in the native card's order: a retired link's
         * word (the JNI handle answers it before the card), then a refused pairing's `6A88`, else `9000`. */
        fun presented(): Int = when {
            retiredSw != 0 -> retiredSw
            pairingRefused -> 0x6A88
            else -> 0x9000
        }
    }

    /** An endpoint modelled on a responder awaiting its first message: a [BAD_CRC] frame is dropped unread, a
     * [GARBAGE] message ends it refused, any other is served; a [decoy] refuses every message it can read. */
    private class FakeEndpoint(
        val desktop: ByteArray,
        val pairing: Boolean = false,
        val perPump: Int = Int.MAX_VALUE, // messages one pump() serves at most
        val decoy: Boolean = false,
    ) : NfcEndpoint {
        val delivered = mutableListOf<ByteArray>()
        val toSend = ArrayDeque<ByteArray>()
        var held = false
        var holds = false // a person is asked what it holds
        var spent = false
        var refusesPairing = false // ended on a first message it could not read
        var fails = false // ended by failing
        var failPump: Throwable? = null
        var failDeliver: Throwable? = null
        var released = 0
        private var consumed = 0

        override fun deliverInbound(frame: ByteArray) {
            failDeliver?.let { throw it }
            delivered += frame
        }
        override fun pump(): Int {
            failPump?.let { throw it }
            var served = 0
            while (served < perPump && consumed < delivered.size && !spent) {
                val frame = delivered[consumed++]
                if (frame[0] == BAD_CRC) continue
                if (decoy || frame[0] == GARBAGE) {
                    spent = true
                    refusesPairing = true
                } else {
                    toSend.addLast(byteArrayOf(0x70, frame[0]))
                }
                served++
            }
            return served
        }
        override fun takeOutbound(): ByteArray? = toSend.removeFirstOrNull()
        override fun refuseHeld(): Boolean = held.also {
            if (it) toSend.addLast(byteArrayOf(0x0E))
            held = false
        }
        override fun holdsQuestion(): Boolean = holds
        override fun isSpent(): Boolean = spent
        override fun refusedPairing(): Boolean = refusesPairing
        override fun failed(): Boolean = fails
        override fun release() {
            released++
        }
    }

    private val card = FakeCard()
    private val opened = mutableListOf<FakeEndpoint>()
    private val decoys = mutableListOf<FakeEndpoint>()
    private var refuseOpen: Throwable? = null
    private var refuseDecoy: Throwable? = null
    private var armedPairing: HostCardUri.HostCard? = null // the card the app armed a pairing for
    private val posted = ArrayDeque<() -> Unit>()
    private val delayed = mutableListOf<Pair<Long, () -> Unit>>() // what the holder asked to run later, and when
    private val silent = mutableListOf<() -> Unit>() // what the silence check asked to run later
    private var clockMs = 0L
    /** A host that asks a person ([asks]) and records each endpoint it was told ended. */
    private class RecordingHost(var asks: Boolean) : NfcHeldHost {
        var turns = 0
        val ended = mutableListOf<NfcEndpoint>()
        override fun turn(endpoint: NfcEndpoint): Boolean = asks.also { turns++ }
        override fun ended(endpoint: NfcEndpoint) {
            ended += endpoint
        }
    }

    private val host = RecordingHost(asks = false)

    private val log = RecordingSteps()
    private val holder = NfcLinkHolder(
        card,
        object : NfcEndpointOpener {
            override fun open(open: NfcOpen): NfcEndpoint? {
                refuseOpen?.let { throw it }
                return when {
                    pairingAnswers(open, armedPairing, card) ->
                        FakeEndpoint(open.desktopStatic, pairing = true).also { opened += it }
                    open.answeredStatic -> FakeEndpoint(open.desktopStatic).also { opened += it }
                    else -> null
                }
            }

            override fun decoy(open: NfcOpen): NfcEndpoint {
                refuseDecoy?.let { throw it }
                return FakeEndpoint(open.desktopStatic, decoy = true).also { decoys += it }
            }
        },
        post = { posted.addLast(it); true },
        log = log,
        postDelayed = { ms, block -> delayed += ms to block; true },
        heldHost = host,
        nanos = { clockMs * 1_000_000L },
        silenceDelayed = { _, block -> silent += block; true },
    )

    /** Run what the silence check asked for, as the drive thread would once its time came. */
    private fun runSilent() = silent.toList().also { silent.clear() }.forEach { it() }

    private fun drive() {
        while (posted.isNotEmpty()) posted.removeFirst()()
    }

    /** The reader comes back: a SELECT, then the GET presenting the link's id; the word that GET meets. */
    private fun presentAfterSelect(): Int {
        holder.selected()
        return card.presented()
    }

    /** An opener that serves what [serve] returns, and a fresh decoy for any link it does not serve. */
    private fun openerOf(serve: (NfcOpen) -> NfcEndpoint?) = object : NfcEndpointOpener {
        override fun open(open: NfcOpen): NfcEndpoint? = serve(open)
        override fun decoy(open: NfcOpen): NfcEndpoint = FakeEndpoint(open.desktopStatic, decoy = true)
    }

    private fun hostCard(desktop: Int) = HostCardUri.HostCard(byteArrayOf(desktop.toByte()), TOKEN, emptyList())

    /** A link of desktop 7 with its session open. */
    private fun openSession(): FakeEndpoint {
        card.open(desktop = 7, answered = true)
        holder.respond(byteArrayOf())
        drive()
        return opened.last()
    }

    @Test
    fun `a live link takes its id after a SELECT, and its frames go on`() {
        val ep = openSession()
        assertEquals(0x9000, presentAfterSelect())
        card.inbound.addLast(byteArrayOf(1))
        holder.respond(byteArrayOf())
        drive()
        assertArrayEquals(byteArrayOf(1), ep.delivered.single())
        assertTrue(card.retiredWith.isEmpty())
    }

    @Test
    fun `a session that ended keeps its link for its last frames, and the next SELECT retires it`() {
        val ep = openSession()
        ep.toSend.addLast(byteArrayOf(0x55))
        ep.spent = true
        holder.respond(byteArrayOf())
        drive()
        assertArrayEquals("its last frame is queued for the reader", byteArrayOf(0x55), card.outbound.single().second)
        assertTrue("nothing refuses a reader still in the field", card.retiredWith.isEmpty())
        assertEquals("the reader back finds no link to resume", 0x6986, presentAfterSelect())
        assertEquals(listOf(1 to 0x6986), card.retiredWith)
        assertEquals(0x6986, presentAfterSelect())
        assertEquals("one retirement for the link", 1, card.retiredWith.size)
    }

    @Test
    fun `a session that failed is a fault, and one that ended is not`() {
        openSession().spent = true
        holder.respond(byteArrayOf())
        drive()
        assertEquals("a session that was closed", emptyList<String>(), log.faults)
        openSession().apply { spent = true; fails = true }
        repeat(2) {
            holder.respond(byteArrayOf())
            drive()
        }
        assertEquals(listOf("link 2: the session failed"), log.faults)
        assertTrue("its link ends as any other: $card", card.retiredWith.isEmpty())
    }

    @Test
    fun `a SELECT after an ended session retires no newer link`() {
        openSession().spent = true
        holder.respond(byteArrayOf())
        drive()
        openSession()
        assertEquals(0x9000, presentAfterSelect())
        assertTrue(card.retiredWith.isEmpty())
    }

    @Test
    fun `a disarm, a failed endpoint, a reader away or a left pairing has the presented id refused`() {
        openSession()
        holder.disarm()
        drive()
        assertEquals("disarmed", 0x6986, presentAfterSelect())
        val failing = openSession()
        failing.failPump = IllegalStateException("roster write failed")
        card.inbound.addLast(byteArrayOf(1))
        holder.respond(byteArrayOf())
        drive()
        assertEquals("a failed endpoint", 0x6986, presentAfterSelect())
        openSession()
        holder.fieldLost()
        drive()
        delayed.last().second()
        assertEquals("a reader away past the limit", 0x6986, presentAfterSelect())
        armedPairing = hostCard(9)
        card.open(desktop = 9, answered = false)
        holder.respond(byteArrayOf())
        drive()
        val pairing = opened.last()
        holder.end("the pairing was left", which = { it === pairing }) {}
        drive()
        assertEquals("a left pairing", 0x6986, presentAfterSelect())
        assertEquals(4, card.retiredWith.size)
    }

    @Test
    fun `a refused pairing keeps its own word for the presented id, as does an opener's refusal`() {
        val ep = openSession()
        ep.spent = true
        ep.refusesPairing = true
        card.inbound.addLast(byteArrayOf(2))
        holder.respond(byteArrayOf())
        drive()
        assertEquals("the desktop is told to pair again", 0x6A88, presentAfterSelect())
        assertTrue(card.retiredWith.isEmpty())
        refuseOpen = NfcRefusal(0x6A82, "the app is locked")
        card.open(desktop = 7, answered = true)
        holder.respond(byteArrayOf())
        drive()
        assertEquals(0x6A82, presentAfterSelect())
    }

    @Test
    fun `a desktop the phone named itself to gets a session, and frames cross both ways under its link`() {
        card.open(desktop = 7, answered = true)
        card.inbound.addLast(byteArrayOf(1))
        holder.respond(byteArrayOf())
        drive()
        assertEquals(1, opened.size)
        assertArrayEquals(byteArrayOf(7), opened[0].desktop)
        assertArrayEquals(byteArrayOf(1), opened[0].delivered.single())
        assertEquals(1, card.outbound.size)
        assertEquals(card.generation, card.outbound[0].first)
        assertArrayEquals(byteArrayOf(0x70, 1), card.outbound[0].second)
    }

    @Test
    fun `an endpoint that never stops serving yields the drive thread each turn, and a disarm behind it runs`() {
        var pumps = 0
        val endless = object : NfcEndpoint {
            override fun deliverInbound(frame: ByteArray) {}
            override fun pump(): Int = 1.also { pumps++ } // reports progress and never runs dry
            override fun takeOutbound(): ByteArray? = null
            override fun refuseHeld(): Boolean = false
            override fun isSpent(): Boolean = false
            override fun release() {}
        }
        val spinning = NfcLinkHolder(
            card, openerOf { endless }, post = { posted.addLast(it); true }, log = {},
        )
        card.open(desktop = 7, answered = true)
        card.inbound.addLast(byteArrayOf(1))
        spinning.respond(byteArrayOf())
        posted.removeFirst()()
        assertEquals(NfcLinkHolder.MAX_PUMPS_PER_TURN, pumps)
        assertEquals("the endpoint's next round is a turn of its own", 1, posted.size)
        spinning.disarm()
        posted.removeFirst()() // the yielded turn: pumped again, up to the cap, with nothing new delivered
        assertEquals(2 * NfcLinkHolder.MAX_PUMPS_PER_TURN, pumps)
        posted.removeFirst()() // the disarm, queued behind it, ends the link
        drive()
        assertEquals("nothing pumps the ended endpoint", 2 * NfcLinkHolder.MAX_PUMPS_PER_TURN, pumps)
        assertTrue(posted.isEmpty())
    }

    @Test
    fun `a trace gets each opening's time and each turn that moved a frame, and nothing for an idle turn`() {
        val traced = mutableListOf<String>()
        var clock = 0L
        val traceHolder = NfcLinkHolder(
            card,
            openerOf { open ->
                clock += 2_000_000
                if (open.answeredStatic) FakeEndpoint(open.desktopStatic, perPump = 1) else null
            },
            post = { posted.addLast(it); true },
            log = {},
            trace = { traced += it },
            nanos = { clock },
        )
        card.open(desktop = 7, answered = true)
        card.inbound.addLast(byteArrayOf(1))
        card.inbound.addLast(byteArrayOf(2))
        traceHolder.respond(byteArrayOf())
        drive()
        assertEquals(
            listOf("link 1: opening took 2000 us", "drive turn: in 2, pumped 2, out 2, 2000 us"),
            traced,
        )
        traced.clear()
        traceHolder.respond(byteArrayOf()) // a poll that moved nothing
        drive()
        assertTrue(traced.isEmpty())

        // A desktop nothing here serves gets the decoy, which refuses what it wrote and is released in that turn.
        card.open(desktop = 9, answered = false)
        card.inbound.addLast(byteArrayOf(3))
        traceHolder.respond(byteArrayOf())
        drive()
        assertEquals(
            listOf(
                "link 2: opening took 2000 us",
                "drive turn (no endpoint): in 1, pumped 1, out 0, 2000 us",
            ),
            traced,
        )
    }

    @Test
    fun `an unpaired desktop gets the decoy, which takes what it wrote and sends nothing`() {
        card.open(desktop = 9, answered = false)
        card.inbound.addLast(byteArrayOf(BAD_CRC))
        holder.respond(byteArrayOf())
        drive()
        assertTrue(opened.isEmpty())
        assertArrayEquals(byteArrayOf(BAD_CRC), decoys.single().delivered.single())
        assertTrue(card.inbound.isEmpty())
        assertTrue(card.outbound.isEmpty())
    }

    @Test
    fun `a matched and an unmatched OPEN meet a bad frame and a garbage message alike`() {
        for (answered in listOf(true, false)) {
            card.open(desktop = 9, answered = answered)
            card.inbound.addLast(byteArrayOf(BAD_CRC))
            holder.respond(byteArrayOf())
            drive()
            assertEquals("a bad frame is silent (answered=$answered)", 0x9000, presentAfterSelect())
            assertTrue(card.outbound.isEmpty())
            card.inbound.addLast(byteArrayOf(GARBAGE))
            holder.respond(byteArrayOf())
            drive()
            assertEquals("a garbage message is refused (answered=$answered)", 0x6A88, presentAfterSelect())
            assertTrue(card.retiredWith.isEmpty())
        }
        assertEquals(listOf(1, 2), card.refusedPairings)
    }

    @Test
    fun `a thousand unmatched OPENs each release their decoy`() {
        repeat(1000) {
            card.open(desktop = 9, answered = false)
            holder.respond(byteArrayOf())
            drive()
        }
        holder.disarm()
        drive()
        assertEquals(1000, decoys.size)
        assertTrue("every decoy is closed once", decoys.all { it.released == 1 })
    }

    @Test
    fun `a decoy that will not open leaves the link refused as no link`() {
        refuseDecoy = IllegalStateException("the identity does not open")
        card.open(desktop = 9, answered = false)
        holder.respond(byteArrayOf())
        drive()
        assertEquals(listOf(1 to 0x6986), card.retiredWith)
    }

    @Test
    fun `a decoy is refused at its first message, to that link only, and never before it`() {
        card.open(desktop = 9, answered = false)
        holder.respond(byteArrayOf())
        drive()
        assertTrue("no frame yet: nothing to refuse", card.refusedPairings.isEmpty())
        card.inbound.addLast(byteArrayOf(1))
        holder.respond(byteArrayOf())
        drive()
        assertEquals(listOf(1), card.refusedPairings)
        assertTrue("a refusal is no retirement: another reader still hears 6986", card.retiredWith.isEmpty())
        card.inbound.addLast(byteArrayOf(2))
        holder.respond(byteArrayOf())
        drive()
        assertEquals("refused once", listOf(1), card.refusedPairings)
        card.open(desktop = 9, answered = false)
        card.inbound.addLast(byteArrayOf(1))
        holder.respond(byteArrayOf())
        drive()
        assertEquals("the next link's pairing is its own", listOf(1, 2), card.refusedPairings)
    }

    @Test
    fun `a session that ends on a first message it cannot read refuses the pairing and gives the slot back`() {
        card.open(desktop = 7, answered = true)
        card.inbound.addLast(byteArrayOf(1))
        opened.clear()
        holder.respond(byteArrayOf())
        drive()
        val ep = opened.single()
        ep.spent = true
        ep.refusesPairing = true
        card.inbound.addLast(byteArrayOf(2))
        holder.respond(byteArrayOf())
        drive()
        assertEquals(listOf(1), card.refusedPairings)
        assertEquals(1, ep.released)
        assertTrue("no other word over the refusal", card.retiredWith.isEmpty())
    }

    @Test
    fun `a session that ends for any other reason refuses no pairing`() {
        card.open(desktop = 7, answered = true)
        card.inbound.addLast(byteArrayOf(1))
        holder.respond(byteArrayOf())
        drive()
        opened.single().spent = true
        holder.respond(byteArrayOf())
        drive()
        assertTrue(card.refusedPairings.isEmpty())
        assertEquals(1, opened.single().released)
    }

    @Test
    fun `a pairing refused for a reason of its own keeps that word, and an armed pairing is never refused`() {
        refuseOpen = NfcRefusal(0x6985, "the slot is busy")
        card.open(desktop = 9, answered = false)
        card.inbound.addLast(byteArrayOf(1))
        holder.respond(byteArrayOf())
        drive()
        assertEquals(listOf(1 to 0x6985), card.retiredWith)
        assertTrue(card.refusedPairings.isEmpty())
        refuseOpen = null
        armedPairing = hostCard(9)
        card.open(desktop = 9, answered = false)
        card.inbound.addLast(byteArrayOf(1))
        holder.respond(byteArrayOf())
        drive()
        assertTrue(opened.single().pairing)
        assertTrue(card.refusedPairings.isEmpty())
    }

    @Test
    fun `an unpaired desktop whose card the app armed gets the pairing, and frames cross both ways`() {
        armedPairing = hostCard(9)
        card.open(desktop = 9, answered = false)
        card.inbound.addLast(byteArrayOf(1))
        holder.respond(byteArrayOf())
        drive()
        assertTrue(opened.single().pairing)
        assertArrayEquals(byteArrayOf(1), opened[0].delivered.single())
        assertArrayEquals(byteArrayOf(0x70, 1), card.outbound.single().second)
    }

    @Test
    fun `a pairing answers the request that names the armed card, a desktop of the roster included`() {
        val armed = hostCard(9)
        fun open(sender: Int, answered: Boolean) =
            NfcOpen(1, byteArrayOf(sender.toByte()), answered, ByteArray(16), byteArrayOf(sender.toByte()))
        assertTrue(pairingAnswers(open(9, answered = false), armed, card))
        assertTrue(!pairingAnswers(open(8, answered = false), armed, card))
        assertTrue("a re-pairing wins over the roster", pairingAnswers(open(9, answered = true), armed, card))
        assertTrue(!pairingAnswers(open(9, answered = false), null, card))
        val otherToken = HostCardUri.HostCard(byteArrayOf(9), ByteArray(16) { 1 }, emptyList())
        assertTrue("another card of that desktop", !pairingAnswers(open(9, answered = false), otherToken, card))
    }

    @Test
    fun `a new link releases the old session and starts its own`() {
        card.open(desktop = 7, answered = true)
        holder.respond(byteArrayOf())
        drive()
        card.open(desktop = 8, answered = true)
        card.inbound.addLast(byteArrayOf(2))
        holder.respond(byteArrayOf())
        drive()
        assertEquals(2, opened.size)
        assertEquals(1, opened[0].released)
        assertTrue(opened[0].delivered.isEmpty())
        assertArrayEquals(byteArrayOf(2), opened[1].delivered.single())
        assertEquals(0, opened[1].released)
        assertTrue("a new OPEN replaces the link itself: nothing to retire", card.retiredWith.isEmpty())
    }

    @Test
    fun `an endpoint dropped for a disarm or a failure retires the link at once, an ended one at the next SELECT`() {
        // Disarmed: the app left the front or locked.
        card.open(desktop = 7, answered = true)
        holder.respond(byteArrayOf())
        drive()
        holder.disarm()
        drive()
        assertEquals("its WRITE and GET are refused from now on", listOf(1 to 0x6986), card.retiredWith)
        // Ended: the session closed or failed in the protocol.
        card.open(desktop = 7, answered = true)
        holder.respond(byteArrayOf())
        drive()
        opened[1].spent = true
        holder.respond(byteArrayOf())
        drive()
        assertEquals("an ended session's last frames stay for the reader in the field", 1, card.retiredWith.size)
        holder.selected()
        assertEquals("the next SELECT retires it", 2 to 0x6986, card.retiredWith.last())
        // Failed: the endpoint threw.
        card.open(desktop = 7, answered = true)
        holder.respond(byteArrayOf())
        drive()
        opened[2].failPump = IllegalStateException("roster write failed")
        card.inbound.addLast(byteArrayOf(1))
        holder.respond(byteArrayOf())
        drive()
        assertEquals(1, opened[2].released)
        assertEquals(3 to 0x6986, card.retiredWith.last())
        // Nothing to drop: a disarm with no endpoint retires nothing.
        holder.disarm()
        drive()
        assertEquals(3, card.retiredWith.size)
    }

    @Test
    fun `a held signature or verification no one is asked about is answered at once and the answer goes out`() {
        card.open(desktop = 7, answered = true)
        holder.respond(byteArrayOf())
        drive()
        opened[0].held = true
        holder.respond(byteArrayOf())
        drive()
        assertArrayEquals(byteArrayOf(0x0E), card.outbound.single().second)
    }

    @Test
    fun `an ended session sends its last frames, then gives the slot back`() {
        card.open(desktop = 7, answered = true)
        holder.respond(byteArrayOf())
        drive()
        opened[0].toSend.addLast(byteArrayOf(0x55))
        opened[0].spent = true
        holder.respond(byteArrayOf())
        drive()
        assertArrayEquals(byteArrayOf(0x55), card.outbound.single().second)
        assertEquals(1, opened[0].released)
    }

    @Test
    fun `a session that will not open leaves the holder serving the next link`() {
        refuseOpen = IllegalStateException("not paired")
        card.open(desktop = 7, answered = true)
        holder.respond(byteArrayOf())
        drive()
        assertTrue(opened.isEmpty())
        assertEquals("the link gets the decoy", 1, decoys.size)
        refuseOpen = null
        card.open(desktop = 7, answered = true)
        holder.respond(byteArrayOf())
        drive()
        assertEquals(1, opened.size)
    }

    @Test
    fun `arming names the phone to the paired desktops, disarming to no one and ends the session`() {
        holder.arm(byteArrayOf(1), listOf(byteArrayOf(7)))
        assertArrayEquals(byteArrayOf(1), card.phone)
        assertArrayEquals(byteArrayOf(7), card.paired.single())
        card.open(desktop = 7, answered = true)
        holder.respond(byteArrayOf())
        drive()
        holder.disarm()
        drive()
        assertNull(card.phone)
        assertTrue(card.paired.isEmpty())
        assertEquals(1, opened[0].released)
    }

    @Test
    fun `ending the pairing an OPEN opened gives the slot back and retires the link with no further frame`() {
        armedPairing = hostCard(9)
        card.open(desktop = 9, answered = false)
        holder.respond(byteArrayOf())
        drive()
        val pairing = opened.single()
        var ended: NfcEndpoint? = null
        holder.end("the pairing was left", which = { it === pairing }) { ended = it }
        drive()
        assertTrue("the pairing endpoint was the one ended", ended === pairing)
        assertEquals("its slot was given back", 1, pairing.released)
        assertEquals("its link was retired", listOf(1 to 0x6986), card.retiredWith)
        // What the reader writes on that link afterwards reaches no endpoint.
        card.inbound.addLast(byteArrayOf(1))
        holder.respond(byteArrayOf())
        drive()
        assertTrue(pairing.delivered.isEmpty())
    }

    @Test
    fun `ending picks only its own endpoint, and a gone drive thread answers at once`() {
        card.open(desktop = 7, answered = true)
        holder.respond(byteArrayOf())
        drive()
        var heard = 0
        var ended: NfcEndpoint? = opened[0]
        holder.end("the pairing was left", which = { false }) { heard++; ended = it }
        drive()
        assertEquals(1, heard)
        assertNull("a session is not the pairing's to end", ended)
        assertEquals(0, opened[0].released)
        assertTrue(card.retiredWith.isEmpty())
        val gone = NfcLinkHolder(card, openerOf { null }, post = { false }, log = {})
        var answered = false
        gone.end("the pairing was left", which = { true }) { answered = it == null }
        assertTrue(answered)
    }

    @Test
    fun `commands answered while a turn is queued queue no second turn`() {
        holder.respond(byteArrayOf())
        holder.respond(byteArrayOf())
        assertEquals(1, posted.size)
        drive()
        holder.respond(byteArrayOf())
        assertEquals(1, posted.size)
        assertEquals(3, card.responds)
    }

    @Test
    fun `an endpoint whose delivery throws is dropped and refused, and the next OPEN is served`() {
        card.open(desktop = 7, answered = true)
        holder.respond(byteArrayOf())
        drive()
        opened[0].failDeliver = IllegalStateException("reassembly")
        card.inbound.addLast(byteArrayOf(1))
        holder.respond(byteArrayOf())
        drive()
        assertEquals(1, opened[0].released)
        assertEquals(listOf("the link's endpoint failed: IllegalStateException"), log.faults)
        assertEquals(listOf(1 to 0x6986), card.retiredWith)
        card.open(desktop = 7, answered = true)
        card.inbound.addLast(byteArrayOf(2))
        holder.respond(byteArrayOf())
        drive()
        assertArrayEquals(byteArrayOf(2), opened[1].delivered.single())
    }

    @Test
    fun `a post the drive thread refuses lets the next command schedule again`() {
        var accept = false
        val flaky = NfcLinkHolder(
            card, openerOf { null }, post = { if (accept) posted.addLast(it); accept }, log = log,
        )
        flaky.respond(byteArrayOf())
        assertTrue(posted.isEmpty())
        assertEquals(listOf("the drive thread is gone; the link is not served"), log.faults)
        accept = true
        flaky.respond(byteArrayOf())
        assertEquals(1, posted.size)
    }

    @Test
    fun `an OPEN taken while the one before is still opening gets its own endpoint, and the stale one is released`() {
        var reopen = true
        val racing = NfcLinkHolder(
            card,
            openerOf { open ->
                // The reader sends a new OPEN while this one is still being opened.
                if (reopen) {
                    reopen = false
                    card.open(desktop = 8, answered = true)
                }
                FakeEndpoint(open.desktopStatic).also { opened += it }
            },
            post = { posted.addLast(it); true },
            log = {},
        )
        card.open(desktop = 7, answered = true)
        racing.respond(byteArrayOf())
        drive()
        racing.respond(byteArrayOf())
        drive()
        assertEquals(2, opened.size)
        assertEquals(1, opened[0].released)
        assertArrayEquals(byteArrayOf(8), opened[1].desktop)
        card.inbound.addLast(byteArrayOf(3))
        racing.respond(byteArrayOf())
        drive()
        assertArrayEquals(byteArrayOf(3), opened[1].delivered.single())
        assertEquals(0, opened[1].released)
    }

    @Test
    fun `an opener's refusal leaves the link refused with its word, and any other throw with the decoy`() {
        refuseOpen = NfcRefusal(0x6985, "the slot is busy")
        card.open(desktop = 7, answered = true)
        holder.respond(byteArrayOf())
        drive()
        assertEquals(listOf(1 to 0x6985), card.retiredWith)
        assertTrue("a refusal gets no decoy", decoys.isEmpty())
        assertTrue("a busy slot is an answer, not a fault", log.faults.isEmpty())
        refuseOpen = IllegalStateException("broken")
        card.open(desktop = 7, answered = true)
        card.inbound.addLast(byteArrayOf(BAD_CRC))
        holder.respond(byteArrayOf())
        drive()
        assertEquals(listOf("link 2: the endpoint did not open: IllegalStateException"), log.faults)
        assertEquals("a throw is no refusal", 1, card.retiredWith.size)
        assertEquals("a bad frame is silent, as to a session", 0x9000, presentAfterSelect())
        card.inbound.addLast(byteArrayOf(1))
        holder.respond(byteArrayOf())
        drive()
        assertEquals("a whole message is refused, as to a session", 0x6A88, presentAfterSelect())
        refuseOpen = null
        card.open(desktop = 9, answered = false)
        holder.respond(byteArrayOf())
        drive()
        assertEquals("the decoy for an unarmed desktop is no refusal", 1, card.retiredWith.size)
        assertEquals(2, decoys.size)
    }

    @Test
    fun `a reader that stays away past the limit ends the link's endpoint and the link`() {
        card.open(desktop = 7, answered = true)
        holder.respond(byteArrayOf())
        drive()
        holder.fieldLost()
        drive()
        assertEquals(NfcLinkHolder.ABSENCE_LIMIT_MS, delayed.single().first)
        delayed.single().second()
        assertEquals(1, opened[0].released)
        assertEquals(listOf(1 to 0x6986), card.retiredWith)
    }

    @Test
    fun `a command or a SELECT within the limit keeps the link`() {
        card.open(desktop = 7, answered = true)
        holder.respond(byteArrayOf())
        drive()
        holder.fieldLost()
        drive()
        holder.respond(byteArrayOf()) // the reader is back
        drive()
        delayed.removeAt(0).second()
        holder.fieldLost()
        drive()
        holder.fieldPresent() // a SELECT, which the card does not see
        drive()
        delayed.removeAt(0).second()
        assertEquals(0, opened[0].released)
        assertTrue(card.retiredWith.isEmpty())
        holder.fieldLost()
        drive()
        delayed.removeAt(0).second()
        assertEquals("the last absence was not interrupted", 1, opened[0].released)
    }

    @Test
    fun `a reader on the field that sends nothing past the limit ends the link`() {
        card.open(desktop = 7, answered = true)
        holder.respond(byteArrayOf())
        drive()
        clockMs += 29_999L
        runSilent()
        assertEquals(0, opened[0].released)
        clockMs += 1L
        runSilent()
        assertEquals(1, opened[0].released)
        assertEquals(listOf(1 to 0x6986), card.retiredWith)
    }

    @Test
    fun `a command within the silence limit keeps the link on the reader`() {
        card.open(desktop = 7, answered = true)
        holder.respond(byteArrayOf())
        drive()
        clockMs += 20_000L
        holder.respond(byteArrayOf())
        drive()
        clockMs += 20_000L
        runSilent()
        assertEquals("the command at 20 s restarted the limit", 0, opened[0].released)
        clockMs += 10_000L
        runSilent()
        assertEquals(1, opened[0].released)
    }

    @Test
    fun `an answer flushed to the card restarts the silence limit`() {
        card.open(desktop = 7, answered = true)
        holder.respond(byteArrayOf())
        drive()
        clockMs += 20_000L
        holder.flush()
        drive()
        clockMs += 20_000L
        runSilent()
        assertEquals("the flush at 20 s restarted the limit", 0, opened[0].released)
        clockMs += 10_000L
        runSilent()
        assertEquals(1, opened[0].released)
    }

    @Test
    fun `a person deciding keeps a silent link`() {
        val ep = heldOnTheReader()
        clockMs += 10 * NfcLinkHolder.ABSENCE_LIMIT_MS
        runSilent()
        runSilent()
        assertEquals(0, ep.released)
        assertTrue(card.retiredWith.isEmpty())
    }

    /** A session open on link 1 with the host asking a person, the request held, and one idle GET served. */
    private fun heldOnTheReader(): FakeEndpoint {
        host.asks = true
        card.open(desktop = 7, answered = true)
        holder.respond(byteArrayOf())
        drive()
        return opened.single().also {
            it.held = true
            it.holds = true
            holder.respond(byteArrayOf())
            drive()
        }
    }

    @Test
    fun `a held signature or verification waits for the person the host asks, and the reader's GETs find nothing`() {
        val ep = heldOnTheReader()
        assertTrue("the request was not refused", ep.held)
        assertTrue("nothing went out while the person decides", card.outbound.isEmpty())
        assertEquals(2, host.turns)
    }

    @Test
    fun `the answer a person gives goes out on a flush, with no command from the reader`() {
        val ep = heldOnTheReader()
        val commands = card.responds
        ep.holds = false
        ep.toSend.addLast(byteArrayOf(0x3A)) // the sealed answer
        holder.flush()
        drive()
        assertArrayEquals(byteArrayOf(0x3A), card.outbound.single().second)
        assertEquals(commands, card.responds)
        assertTrue("a flush with the reader present arms no absence check", delayed.isEmpty())
    }

    @Test
    fun `a reader away while a person decides keeps the link, and the answer then has a whole limit to go out`() {
        val ep = heldOnTheReader()
        holder.fieldLost()
        drive()
        delayed.removeAt(0).second() // the limit passes while the person decides
        assertEquals("the link waits for the decision", 0, ep.released)
        assertTrue(card.retiredWith.isEmpty())
        assertEquals(NfcLinkHolder.ABSENCE_LIMIT_MS, delayed.single().first)
        ep.holds = false
        ep.toSend.addLast(byteArrayOf(0x3A))
        holder.flush()
        drive()
        assertArrayEquals(byteArrayOf(0x3A), card.outbound.single().second)
        assertEquals("the answer restarts the absence", 2, delayed.size)
        delayed.removeAt(0).second() // the check armed before the answer is void
        assertEquals(0, ep.released)
        delayed.removeAt(0).second()
        assertEquals("a reader that does not come back for the answer ends the link", 1, ep.released)
        assertEquals(listOf(1 to 0x6986), card.retiredWith)
    }

    @Test
    fun `a reader back for the answer keeps the link past the check the answer armed`() {
        val ep = heldOnTheReader()
        holder.fieldLost()
        drive()
        ep.holds = false
        holder.flush()
        drive()
        assertEquals(2, delayed.size)
        holder.respond(byteArrayOf()) // the reader is back and takes the answer
        drive()
        holder.flush()
        drive()
        assertEquals("a flush after a command arms nothing", 2, delayed.size)
        holder.fieldLost()
        drive()
        holder.fieldPresent() // a SELECT: back again
        drive()
        holder.flush()
        drive()
        assertEquals("a flush after a SELECT arms nothing", 3, delayed.size)
        delayed.toList().forEach { it.second() }
        assertEquals(0, ep.released)
    }

    @Test
    fun `an endpoint released for any reason is told to the host first`() {
        val first = heldOnTheReader()
        card.open(desktop = 8, answered = true)
        holder.respond(byteArrayOf())
        drive()
        assertEquals(listOf<NfcEndpoint>(first), host.ended)
        holder.disarm()
        drive()
        assertEquals(listOf<NfcEndpoint>(first, opened[1]), host.ended)
    }

    private companion object {
        val TOKEN = ByteArray(16)
        const val BAD_CRC: Byte = 0x0B
        const val GARBAGE: Byte = 0x0E
    }
}
