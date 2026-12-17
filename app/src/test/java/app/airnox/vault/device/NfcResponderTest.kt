package app.airnox.vault.device

import app.airnox.vault.diag.RecordingSteps
import app.airnox.vault.transport.HostCardUri
import app.airnox.vault.transport.NfcApduGate
import app.airnox.vault.transport.SapPairingSession
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout

/** The responder's decisions over a scripted card and slot: which OPEN is refused or served, and what a disarm ends. */
class NfcResponderTest {
    /** A drive loop that never ends fails its case instead of hanging the run. */
    @get:Rule
    val timeout: Timeout = Timeout.seconds(30)

    private class FakeCard : NfcCardPort {
        var generation = 0
        var pendingOpen: NfcOpen? = null
        val inbound = ArrayDeque<ByteArray>()
        val responded = mutableListOf<ByteArray>()
        var phone: ByteArray? = null
        var paired: List<ByteArray> = emptyList()
        val retiredWith = mutableListOf<Pair<Int, Int>>()

        fun open(desktop: Int, answered: Boolean) {
            generation++
            inbound.clear()
            retiredSw = 0
            pendingOpen = NfcOpen(generation, static(desktop), answered, challenge, static(desktop) + challenge)
        }

        /** The challenge the last SELECT drew; a request carries the one it was built under. */
        var challenge = ByteArray(16)

        var retiredSw = 0 // the word a retired link answers, as the native card keeps it; 0: not retired

        /** A GET presenting the link's id meets the retired link's word, as on the native card; anything else 9000. */
        override fun respond(capdu: ByteArray): ByteArray {
            responded += capdu
            val presents = capdu.size > 5 && capdu[1] == GET[1]
            return if (presents && retiredSw != 0) NfcApduGate.status(retiredSw) else OK
        }
        override fun takeOpen(): NfcOpen? = pendingOpen.also { pendingOpen = null }
        override fun takeInbound(generation: Int): ByteArray? =
            if (generation == this.generation) inbound.removeFirstOrNull() else null
        override fun queueOutbound(generation: Int, frame: ByteArray): Boolean = generation == this.generation
        override fun setRoster(phoneStatic: ByteArray?, paired: List<ByteArray>) {
            phone = phoneStatic
            this.paired = paired
        }

        var selections = 0
        override fun selected(): ByteArray {
            selections++
            challenge = ByteArray(16) { selections.toByte() }
            return challenge
        }

        override fun requestNames(request: ByteArray, challenge: ByteArray, token: ByteArray, pk: ByteArray): Boolean =
            request.contentEquals(pk + challenge) && token.contentEquals(ByteArray(16))

        fun names(desktop: Int): Boolean = phone != null && paired.any { it.contentEquals(static(desktop)) }
        override fun retire(generation: Int, sw: Int): Boolean = (generation == this.generation).also {
            if (it) {
                retiredWith += generation to sw
                retiredSw = sw
            }
        }
        val refusedPairings = mutableListOf<Int>()
        override fun refusePairing(generation: Int): Boolean =
            (generation == this.generation).also { if (it) refusedPairings += generation }
    }

    private class Driver // what a session holds the slot with

    private class SessionEndpoint(val driver: Driver, val onRelease: () -> Unit) : NfcEndpoint {
        var released = 0
        override val slotOwner: Any get() = driver
        override fun deliverInbound(frame: ByteArray) = Unit
        override fun pump(): Int = 0
        override fun takeOutbound(): ByteArray? = null
        override fun refuseHeld(): Boolean = false
        override fun isSpent(): Boolean = false
        override fun release() {
            released++
            onRelease()
        }
    }

    /** A decoy, as a session pinned to no one answers: it drops a message it cannot read (the core drops up to
     * three) and refuses a pairing's first message ([PAIRING_FIRST]) at once. */
    private class DecoyEndpoint : NfcEndpoint {
        var released = 0
        private val inbound = ArrayDeque<ByteArray>()
        private var refused = false
        override fun deliverInbound(frame: ByteArray) {
            inbound.addLast(frame)
        }
        override fun pump(): Int {
            var read = 0
            while (!refused && inbound.isNotEmpty()) {
                refused = inbound.removeFirst().contentEquals(PAIRING_FIRST)
                read++
            }
            return read
        }
        override fun takeOutbound(): ByteArray? = null
        override fun refuseHeld(): Boolean = false
        override fun isSpent(): Boolean = refused
        override fun refusedPairing(): Boolean = refused
        override fun release() {
            released++
        }
    }

    private class FakeHandshake(var onConfirm: () -> Unit = {}) : PairingHandshake {
        var phase = SapPairingSession.Phase.AWAITING_CONFIRM
        var failure: SapPairingDriver.Outcome? = null
        val confirmed = mutableListOf<String>()
        val toSend = ArrayDeque<ByteArray>() // frames the handshake answers with
        var delivered = 0 // frames not yet pumped
        override fun pump(): Int = delivered.also { delivered = 0 }
        override fun phase(): SapPairingSession.Phase = phase
        override fun sas(): String? = null
        override fun failure(): SapPairingDriver.Outcome? = failure
        override suspend fun confirm(peerName: String): SapPairingDriver.Outcome {
            onConfirm()
            confirmed += peerName
            phase = SapPairingSession.Phase.PAIRED
            return SapPairingDriver.Outcome.Paired("fp")
        }
        override fun reject(): SapPairingDriver.Outcome = SapPairingDriver.Outcome.RejectedByUser
        override suspend fun retryPersist(peerName: String): SapPairingDriver.Outcome =
            SapPairingDriver.Outcome.NotAtCompareStep
        override fun pinnedPeerStatic(): ByteArray? = if (phase == SapPairingSession.Phase.PAIRED) ByteArray(32) else null
        override fun close() = Unit
    }

    private inner class FakePorts : NfcResponderPorts {
        var password: CharArray? = "pw".toCharArray()
        var occupant: Any? = null
        var slotBusy = false // the slot's own open finds it taken, after the state check
        var asyncRelease = false // a release frees the slot only once awaited, as the slot's ledger does
        var openThrows: Throwable? = null
        val calls = mutableListOf<String>()
        val decoys = mutableListOf<DecoyEndpoint>()
        private val pending = mutableListOf<Any>()
        var onStartPairing: () -> Unit = {}
        var onAwait: () -> Unit = {}
        val sessions = mutableListOf<SessionEndpoint>()
        val pairings = mutableListOf<FakeHandshake>()
        val released = mutableListOf<Any>()
        val handoffs = mutableListOf<Deferred<Any?>>()

        override fun appPassword(): CharArray? = password
        override suspend fun roster(): Pair<ByteArray, List<ByteArray>>? = byteArrayOf(1) to listOf(static(7), static(6))
        override fun slotOccupant(): Any? = occupant
        override fun awaitPendingRelease() {
            calls += "await"
            onAwait()
            if (occupant != null && pending.any { it === occupant }) occupant = null
            pending.clear()
        }
        override fun slotBusy(): Boolean = (occupant != null).also { calls += "busy" }
        override fun openDecoy(appPassword: CharArray): NfcEndpoint {
            calls += "decoy"
            return DecoyEndpoint().also { decoys += it }
        }
        override fun openSession(appPassword: CharArray, desktopStatic: ByteArray): NfcEndpoint? {
            calls += "session"
            openThrows?.let { throw it }
            if (slotBusy) return null
            val d = Driver()
            occupant = d
            return SessionEndpoint(d) { releaseAsync(d) }.also { sessions += it }
        }
        override fun startPairing(appPassword: CharArray, card: HostCardUri.HostCard): NfcPairingLink? {
            onStartPairing()
            if (slotBusy) return null
            val h = FakeHandshake()
            occupant = h
            pairings += h
            return NfcPairingLink(h, { h.delivered++ }, { h.toSend.removeFirstOrNull() })
        }
        override fun releaseAsync(owned: Any) {
            released += owned
            if (asyncRelease) pending += owned else if (occupant === owned) occupant = null
        }
        override fun releaseAsyncOnHandoff(owner: Deferred<Any?>) {
            handoffs += owner
        }
    }

    private val card = FakeCard()
    private val ports = FakePorts()
    private val posted = ArrayDeque<() -> Unit>()
    private val log = RecordingSteps()
    private val responder = NfcResponder(
        card, ports, post = { posted.addLast(it); true }, postDelayed = { _, _ -> true }, log = log,
    )
    private val ends = mutableListOf<NfcPairingEnd>()

    private fun drive() {
        while (posted.isNotEmpty()) posted.removeFirst()()
    }

    private fun answer(capdu: ByteArray) =
        responder.answer(capdu, AID, keyguardLocked = false) { byteArrayOf(0x1D) + OK }

    private fun armCard() = runBlocking { responder.arm() }

    /** A reader's command that reaches the card, and the turn the drive thread then takes. */
    private fun command(capdu: ByteArray = GET): ByteArray = answer(capdu).also { drive() }

    private fun hostCard(desktop: Int) =
        HostCardUri.HostCard(ByteArray(32) { desktop.toByte() }, ByteArray(16), emptyList())

    @Test
    fun `an OPEN while another link holds the slot is refused at once and never reaches the card`() {
        armCard()
        ports.occupant = Any() // a BLE or QR session
        assertArrayEquals(REFUSED, answer(OPEN))
        assertTrue(card.responded.isEmpty())
        assertArrayEquals("a WRITE or GET is the card's to answer", OK, answer(GET))
    }

    @Test
    fun `an OPEN replaces the card's own session, and a slot that cannot be read lets it through`() {
        armCard()
        card.open(desktop = 7, answered = true)
        command()
        assertEquals(1, ports.sessions.size)
        assertArrayEquals("the card's own session is no other link", OK, answer(OPEN))
        ports.occupant = null // free, or being changed right now
        assertArrayEquals(OK, answer(OPEN))
    }

    @Test
    fun `an OPEN that loses the slot to another link after the gate is refused on the link`() {
        armCard()
        ports.slotBusy = true
        card.open(desktop = 7, answered = true)
        command()
        assertEquals(listOf(1 to NfcApduGate.SW_CONDITIONS_REFUSED), card.retiredWith)
    }

    @Test
    fun `a locked app opens no session, and its link is refused as locked`() {
        armCard()
        ports.password = null
        card.open(desktop = 7, answered = true)
        command()
        assertTrue(ports.sessions.isEmpty())
        assertEquals(listOf(1 to NfcApduGate.SW_NOT_FOUND), card.retiredWith)
        responder.arm(hostCard(9)) { ends += it }
        card.open(desktop = 9, answered = false)
        command()
        assertTrue(ports.pairings.isEmpty())
        assertEquals(2 to NfcApduGate.SW_NOT_FOUND, card.retiredWith.last())
    }

    @Test
    fun `an app that locks during the release wait opens nothing, and its link is refused as locked`() {
        armCard()
        ports.onAwait = { ports.password = null }
        card.open(desktop = 7, answered = true)
        command()
        assertTrue(ports.sessions.isEmpty())
        assertEquals(listOf(1 to NfcApduGate.SW_NOT_FOUND), card.retiredWith)
    }

    @Test
    fun `the SELECT is answered with the identity and says the reader is there`() {
        armCard()
        assertArrayEquals(byteArrayOf(0x1D) + OK, answer(SELECT))
        assertEquals("the presence note goes to the drive thread", 1, posted.size)
        var given: ByteArray? = null
        responder.answer(SELECT, AID, keyguardLocked = false) { given = it; OK }
        assertArrayEquals("the identity carries the challenge that SELECT drew", card.challenge, given)
    }

    @Test
    fun `every SELECT unbinds the link from its reader at once, answered or refused`() {
        armCard()
        answer(SELECT)
        assertEquals("before the drive thread runs: the reader's next command is already behind it", 1, card.selections)
        assertEquals("the card answered nothing of a SELECT", 0, card.responded.size)
        responder.disarm(NfcApduGate.Readiness.BACKGROUND)
        drive()
        assertArrayEquals(REFUSED, answer(SELECT))
        assertEquals("a refused SELECT too: the system routes the reader's next command here anyway", 2, card.selections)
        assertArrayEquals(NOT_FOUND, answer(byteArrayOf(0x00, 0xA4.toByte(), 0x04, 0x00, 2, 0x0A, 0x0B)))
        assertEquals("and a SELECT of another AID", 3, card.selections)
        answer(GET)
        answer(OPEN)
        assertEquals("a link command is no SELECT", 3, card.selections)
    }

    @Test
    fun `a disarm enters its slot release in the ledger before the drive thread drops the session`() {
        armCard()
        card.open(desktop = 7, answered = true)
        command()
        val session = ports.sessions.single()
        responder.disarm(NfcApduGate.Readiness.BACKGROUND)
        val handoff = ports.handoffs.single()
        assertFalse("tracked before the drop runs", handoff.isCompleted)
        assertEquals(0, session.released)
        drive()
        assertEquals(1, session.released)
        assertTrue(handoff.isCompleted)
        assertTrue("it hands over what held the slot", runBlocking { handoff.await() } === session.driver)
        assertEquals(NfcApduGate.Readiness.BACKGROUND, responder.readiness)
        assertNull(card.phone)
    }

    @Test
    fun `the host going away disarms the card, unless only its configuration changes`() {
        armCard()
        responder.hostGone(changingConfigurations = true)
        assertEquals(NfcApduGate.Readiness.ARMED, responder.readiness)
        responder.hostGone(changingConfigurations = false)
        assertEquals(NfcApduGate.Readiness.BACKGROUND, responder.readiness)
        responder.disarm(NfcApduGate.Readiness.LOCKED)
        responder.hostGone(changingConfigurations = false)
        assertEquals(NfcApduGate.Readiness.LOCKED, responder.readiness)
    }

    @Test
    fun `an armed desktop's OPEN gets the pairing, confirmed and reported once`() {
        armCard()
        responder.arm(hostCard(9)) { ends += it }
        card.open(desktop = 9, answered = false)
        command()
        val handshake = ports.pairings.single()
        handshake.phase = SapPairingSession.Phase.AWAITING_USER_CONFIRM
        card.inbound.addLast(byteArrayOf(1))
        command()
        assertEquals(listOf(SessionParams.DEFAULT_PEER_NAME), handshake.confirmed)
        assertTrue((ends.single() as NfcPairingEnd.Outcome).outcome is SapPairingDriver.Outcome.Paired)
    }

    @Test
    fun `the arming hears the OPEN that opened its pairing and every frame the reader sent it`() {
        armCard()
        var traffic = 0
        responder.arm(hostCard(9), onTraffic = { traffic++ }) { ends += it }
        card.open(desktop = 9, answered = false)
        command()
        assertEquals("the OPEN", 1, traffic)
        card.inbound.addLast(byteArrayOf(1))
        command()
        card.inbound.addLast(byteArrayOf(2))
        command()
        assertEquals("and each frame after it", 3, traffic)
        assertTrue("nothing settled", ends.isEmpty())
    }

    @Test
    fun `disarming the arming ends a pairing an OPEN already opened, and its slot release is tracked at once`() {
        armCard()
        responder.arm(hostCard(9)) { ends += it }
        card.open(desktop = 9, answered = false)
        command()
        val handshake = ports.pairings.single()
        responder.disarm()
        assertEquals(1, ports.handoffs.size)
        drive()
        assertTrue(handshake in ports.released)
        assertTrue(runBlocking { ports.handoffs.single().await() } === handshake)
        assertTrue(ends.isEmpty())
    }

    @Test
    fun `a disarm while the pairing opens gives its slot straight back`() {
        armCard()
        responder.arm(hostCard(9)) { ends += it }
        ports.onStartPairing = { responder.disarm() } // the main thread's Cancel lands mid-open
        card.open(desktop = 9, answered = false)
        command()
        val handshake = ports.pairings.single()
        assertTrue(handshake in ports.released)
        assertNull(ports.occupant)
        card.inbound.addLast(byteArrayOf(1))
        handshake.phase = SapPairingSession.Phase.AWAITING_USER_CONFIRM
        command()
        assertTrue("nothing serves the link", handshake.confirmed.isEmpty())
    }

    @Test
    fun `a Cancel that lands during the confirm loses to it, and the outcome is still reported`() {
        armCard()
        responder.arm(hostCard(9)) { ends += it }
        card.open(desktop = 9, answered = false)
        command()
        val handshake = ports.pairings.single()
        handshake.onConfirm = { responder.disarm() }
        handshake.phase = SapPairingSession.Phase.AWAITING_USER_CONFIRM
        card.inbound.addLast(byteArrayOf(1))
        command()
        assertEquals(1, handshake.confirmed.size)
        assertEquals(1, ends.size)
        assertTrue("the disarm ended nothing", ports.handoffs.isEmpty())
    }

    @Test
    fun `a Cancel before the compare step records nothing`() {
        armCard()
        responder.arm(hostCard(9)) { ends += it }
        card.open(desktop = 9, answered = false)
        command()
        val handshake = ports.pairings.single()
        responder.disarm()
        handshake.phase = SapPairingSession.Phase.AWAITING_USER_CONFIRM
        card.inbound.addLast(byteArrayOf(1))
        command()
        assertTrue(handshake.confirmed.isEmpty())
    }

    @Test
    fun `a pairing that settles leaves a newer arming armed`() {
        armCard()
        responder.arm(hostCard(9)) { ends += it }
        card.open(desktop = 9, answered = false)
        command()
        val first = ports.pairings.single()
        responder.arm(hostCard(8)) { ends += it } // the flow armed for another desktop
        first.phase = SapPairingSession.Phase.AWAITING_USER_CONFIRM
        card.inbound.addLast(byteArrayOf(1))
        command()
        assertEquals(1, ends.size)
        card.open(desktop = 8, answered = false)
        command()
        assertEquals("the newer arming still answers its desktop", 2, ports.pairings.size)
    }

    @Test
    fun `an OPEN the arming no longer matches gets no pairing`() {
        armCard()
        card.open(desktop = 9, answered = false)
        command()
        assertTrue(ports.pairings.isEmpty())
        assertEquals("it gets the decoy", 1, ports.decoys.size)
        assertTrue("an unarmed desktop is not refused", card.retiredWith.isEmpty())
    }

    @Test
    fun `a locked app and a busy slot answer a matched and an unmatched OPEN alike, before any match`() {
        for (answered in listOf(true, false)) {
            armCard()
            ports.password = null
            card.open(desktop = if (answered) 7 else 9, answered = answered)
            command()
            assertEquals("locked (answered=$answered)", card.generation to NfcApduGate.SW_NOT_FOUND, card.retiredWith.last())
            ports.password = "pw".toCharArray()
            ports.occupant = Any() // taken by a BLE session once the OPEN passed the gate
            card.open(desktop = if (answered) 7 else 9, answered = answered)
            command()
            assertEquals("busy (answered=$answered)", card.generation to NfcApduGate.SW_CONDITIONS_REFUSED, card.retiredWith.last())
            ports.occupant = null
        }
        assertTrue("no endpoint and no decoy was opened", ports.sessions.isEmpty() && ports.decoys.isEmpty())
    }

    @Test
    fun `every OPEN awaits the pending release, then reads the slot, then matches, and the decoy unseals once`() {
        armCard()
        card.open(desktop = 9, answered = false)
        command()
        assertEquals(listOf("await", "busy", "decoy"), ports.calls)
        ports.calls.clear()
        card.open(desktop = 7, answered = true)
        command()
        assertEquals(listOf("await", "busy", "session"), ports.calls)
    }

    @Test
    fun `a re-OPEN over the card's own live session is never refused as busy`() {
        armCard()
        ports.asyncRelease = true
        card.open(desktop = 7, answered = true)
        command()
        card.open(desktop = 7, answered = true)
        command()
        assertEquals(2, ports.sessions.size)
        assertTrue(card.retiredWith.isEmpty())
    }

    @Test
    fun `an opener throw gets the decoy, which drops what it cannot read and refuses a pairing as a session does`() {
        armCard()
        ports.openThrows = IllegalStateException("the identity does not open")
        card.open(desktop = 7, answered = true)
        command()
        assertTrue("not retired at once", card.retiredWith.isEmpty())
        val decoy = ports.decoys.single()
        card.inbound.addLast(byteArrayOf(1))
        command()
        assertTrue("a message it cannot read is dropped", card.refusedPairings.isEmpty())
        assertEquals("and the decoy stays", 0, decoy.released)
        card.inbound.addLast(PAIRING_FIRST)
        command()
        assertEquals(listOf(1), card.refusedPairings)
        assertEquals(1, decoy.released)
    }

    @Test
    fun `a desktop both in the roster and armed gets the pairing, an OPEN in the arm window included`() {
        armCard()
        responder.arm(hostCard(7)) { ends += it }
        card.open(desktop = 7, answered = true) // resolved while the roster still named it
        command()
        assertEquals(1, ports.pairings.size)
        assertTrue(ports.sessions.isEmpty())
    }

    @Test
    fun `a SELECT between the OPEN and the drive turn still opens the pairing under the recorded challenge`() {
        armCard()
        responder.arm(hostCard(9)) { ends += it }
        card.open(desktop = 9, answered = false)
        answer(OPEN)
        answer(SELECT) // the card draws a new challenge before the drive thread takes the OPEN
        drive()
        assertEquals(1, ports.pairings.size)
        assertTrue(ports.decoys.isEmpty())
    }

    @Test
    fun `a pairing that fails on its first message, having sent nothing, is refused as a decoy is`() {
        armCard()
        responder.arm(hostCard(9)) { ends += it }
        card.open(desktop = 9, answered = false)
        command()
        val handshake = ports.pairings.single()
        handshake.phase = SapPairingSession.Phase.FAILED
        handshake.failure = SapPairingDriver.Outcome.Malformed
        card.inbound.addLast(byteArrayOf(1))
        command()
        assertEquals(listOf(1), card.refusedPairings)
        assertTrue(card.retiredWith.isEmpty())
        assertEquals("the card's pairing failed: Malformed", log.faults.first())
    }

    @Test
    fun `a pairing that fails after it answered is not refused, since the desktop already heard from it`() {
        armCard()
        responder.arm(hostCard(9)) { ends += it }
        card.open(desktop = 9, answered = false)
        command()
        val handshake = ports.pairings.single()
        handshake.toSend.addLast(byteArrayOf(2))
        card.inbound.addLast(byteArrayOf(1))
        command()
        handshake.phase = SapPairingSession.Phase.FAILED
        handshake.failure = SapPairingDriver.Outcome.Malformed
        card.inbound.addLast(byteArrayOf(3))
        command()
        assertTrue(card.refusedPairings.isEmpty())
    }

    @Test
    fun `a re-pairing armed for a paired desktop names the phone to no one there until it is left`() {
        armCard()
        assertTrue(card.names(7))
        responder.arm(hostCard(7)) { ends += it }
        assertFalse("its OPEN is answered as an unpaired desktop's", card.names(7))
        assertTrue("every other desktop still meets its session", card.names(6))
        responder.disarm()
        assertTrue("a re-pairing left keeps the old record's naming", card.names(7))
    }

    @Test
    fun `a re-pairing's OPEN gets the pairing, and once it settles the phone names itself there again`() {
        armCard()
        responder.arm(hostCard(7)) { ends += it }
        card.open(desktop = 7, answered = card.names(7))
        command()
        val handshake = ports.pairings.single()
        assertTrue("no session was opened over a pairing", ports.sessions.isEmpty())
        handshake.phase = SapPairingSession.Phase.AWAITING_USER_CONFIRM
        card.inbound.addLast(byteArrayOf(1))
        command()
        assertTrue((ends.single() as NfcPairingEnd.Outcome).outcome is SapPairingDriver.Outcome.Paired)
        assertTrue(card.names(7))
    }

    @Test
    fun `serving re-armed while a re-pairing is armed keeps that desktop out`() {
        responder.arm(hostCard(7)) { ends += it }
        armCard()
        assertFalse(card.names(7))
        assertTrue(card.names(6))
    }

    @Test
    fun `a re-pairing armed or left while the card does not serve names the phone to no one`() {
        armCard()
        responder.disarm(NfcApduGate.Readiness.BACKGROUND)
        responder.arm(hostCard(7)) { ends += it }
        responder.disarm()
        assertNull(card.phone)
        assertTrue(card.paired.isEmpty())
    }

    @Test
    fun `a link a lock or the background ended refuses the id its reader presents once the phone serves again`() {
        for (why in listOf(NfcApduGate.Readiness.LOCKED, NfcApduGate.Readiness.BACKGROUND)) {
            armCard()
            card.open(desktop = 7, answered = true)
            command()
            assertArrayEquals("a live link takes its id", OK, command(PRESENT))
            responder.disarm(why)
            drive()
            armCard()
            assertArrayEquals(byteArrayOf(0x1D) + OK, answer(SELECT))
            assertArrayEquals("$why: the old link is not resumed", NO_LINK, command(PRESENT))
        }
    }

    private companion object {
        fun static(desktop: Int) = ByteArray(32) { desktop.toByte() }

        val OK = byteArrayOf(0x90.toByte(), 0x00)
        val REFUSED = byteArrayOf(0x69, 0x85.toByte())
        val NOT_FOUND = byteArrayOf(0x6A, 0x82.toByte())
        val AID = byteArrayOf(0xF0.toByte(), 0x41, 0x49)
        val SELECT = byteArrayOf(0x00, 0xA4.toByte(), 0x04, 0x00, 3) + AID
        val OPEN = byteArrayOf(0x80.toByte(), 0x03, 0, 0, 1, 0x00)
        val GET = byteArrayOf(0x80.toByte(), 0x02, 0, 0, 0)
        val PRESENT = byteArrayOf(0x80.toByte(), 0x02, 0, 0, 16) + ByteArray(16) { 0x11 } + 0
        val NO_LINK = byteArrayOf(0x69, 0x86.toByte())
        val PAIRING_FIRST = byteArrayOf(0x50, 0x49) // what the decoy fake takes for a pairing's first message
    }
}
