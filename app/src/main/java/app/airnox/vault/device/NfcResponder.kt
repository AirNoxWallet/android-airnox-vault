package app.airnox.vault.device

import app.airnox.vault.diag.StepLog
import app.airnox.vault.transport.HostCardUri
import app.airnox.vault.transport.NfcApduGate
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred

/** What [NfcResponder] needs of the app: the vault, the coordinator and the slot ([NfcResponderHolder] wires them). */
internal interface NfcResponderPorts {
    /** The app password, or null while the app is locked. */
    fun appPassword(): CharArray?

    /** This phone's static and the paired desktops' statics, or null when the coordinator cannot read them now. */
    suspend fun roster(): Pair<ByteArray, List<ByteArray>>?

    /** What holds the slot now, read without waiting: null when it is free, or when it cannot be read at once. */
    fun slotOccupant(): Any?

    /** Wait, briefly, for the slot release in flight (the card's own last endpoint's) to finish. */
    fun awaitPendingRelease()

    /** Whether a live session or a pairing holds the slot: the predicate the slot's own open refuses by. */
    fun slotBusy(): Boolean

    /** A session for [desktopStatic] through the slot, its driver the endpoint's [NfcEndpoint.slotOwner]; null: busy. */
    fun openSession(appPassword: CharArray, desktopStatic: ByteArray): NfcEndpoint?

    /** A decoy session outside the slot: a responder over a random static pinned to a random desktop, which no
     * first message can satisfy, with the same work as a real open. Its release closes it at once. */
    fun openDecoy(appPassword: CharArray): NfcEndpoint

    /** A pairing bound to [card] through the slot; null when the slot is busy. */
    fun startPairing(appPassword: CharArray, card: HostCardUri.HostCard): NfcPairingLink?

    fun releaseAsync(owned: Any)

    fun releaseAsyncOnHandoff(owner: Deferred<Any?>)
}

/** A pairing as the slot handed it over: its [handshake] (the driver, the slot's occupant) and its frame queues. */
internal class NfcPairingLink(
    val handshake: PairingHandshake,
    val deliver: (ByteArray) -> Unit,
    val take: () -> ByteArray?,
)

/** The NFC responder's decisions: what each command is answered, which OPEN gets a session or the armed pairing,
 * and what a disarm ends. Every OPEN meets the same checks first: a locked app (`6A82`), then a busy slot
 * (`6985`), only then the match. */
internal class NfcResponder(
    private val card: NfcCardPort,
    private val ports: NfcResponderPorts,
    post: (() -> Unit) -> Boolean,
    postDelayed: (Long, () -> Unit) -> Boolean,
    private val log: StepLog,
    trace: ((String) -> Unit)? = null,
    heldHost: NfcHeldHost = NfcHeldHost.NONE,
) : NfcPairingArming {

    /** Whether the app serves the link now; read on every command. */
    @Volatile
    var readiness: NfcApduGate.Readiness = NfcApduGate.Readiness.LOCKED
        private set

    /** What the last endpoint opened here holds the slot with: an OPEN never counts the card's own link as another. */
    @Volatile
    private var ownSlot: Any? = null

    /** An arming the flow made: [state] moves once, from ARMED to LEFT (a disarm) or to CONFIRMING (the confirm). */
    private class ArmedPairing(
        val card: HostCardUri.HostCard,
        val onTraffic: () -> Unit,
        val onEnd: (NfcPairingEnd) -> Unit,
    ) {
        val state = AtomicInteger(ARMED)
    }

    private val armed = AtomicReference<ArmedPairing?>(null)

    private val rosterLock = Any()

    /** This phone's static and the paired desktops' as [arm] read them; null while the card does not serve. */
    private var roster: Pair<ByteArray, List<ByteArray>>? = null

    /** The pairing endpoint an OPEN opened for an arming. Written on the drive thread. */
    private class OpenedPairing(val armed: ArmedPairing, val endpoint: NfcEndpoint)

    @Volatile
    private var openedPairing: OpenedPairing? = null

    val holder = NfcLinkHolder(
        card,
        object : NfcEndpointOpener {
            override fun open(open: NfcOpen): NfcEndpoint? = this@NfcResponder.open(open)
            override fun decoy(open: NfcOpen): NfcEndpoint = this@NfcResponder.decoy()
        },
        post, log, trace,
        postDelayed = postDelayed, heldHost = heldHost,
    )

    /** The answer to one command, refusals included; [identity] builds the SELECT's answer. Every SELECT, answered
     * or refused, first unbinds the card's link from its reader: the system hands this service the reader's next
     * command either way, and only the reader that opened the link may resume it ([NfcLinkHolder.selected]). */
    fun answer(
        capdu: ByteArray,
        aid: ByteArray,
        keyguardLocked: Boolean,
        identity: (challenge: ByteArray) -> ByteArray,
    ): ByteArray {
        val challenge = if (NfcApduGate.selectedAid(capdu) != null) holder.selected() else null
        return when (val route = NfcApduGate.route(capdu, aid, readiness, keyguardLocked) { slotTakenElsewhere() }) {
            NfcApduGate.Route.Identity -> identity(challenge ?: holder.selected()).also { holder.fieldPresent() }
            NfcApduGate.Route.Card -> holder.respond(capdu)
            is NfcApduGate.Route.Refuse -> NfcApduGate.status(route.sw)
        }
    }

    /** Serve the link: name this phone to the paired desktops read now; one that cannot be read leaves it disarmed. */
    suspend fun arm() {
        val read = ports.roster() ?: return disarm(NfcApduGate.Readiness.LOCKED)
        synchronized(rosterLock) { roster = read }
        nameToRoster()
        readiness = NfcApduGate.Readiness.ARMED
    }

    /** Stop serving, saying [why] to the next command, and end the link's endpoint. */
    fun disarm(why: NfcApduGate.Readiness) {
        readiness = why
        synchronized(rosterLock) { roster = null }
        val handoff = CompletableDeferred<Any?>()
        ports.releaseAsyncOnHandoff(handoff)
        holder.disarm { ended -> handoff.complete(ended?.slotOwner) }
    }

    /** The host went away; unless only for a configuration change, the card stops serving (it stays LOCKED if it was). */
    fun hostGone(changingConfigurations: Boolean) {
        if (changingConfigurations) return
        val locked = readiness == NfcApduGate.Readiness.LOCKED
        disarm(if (locked) NfcApduGate.Readiness.LOCKED else NfcApduGate.Readiness.BACKGROUND)
    }

    /** The field went away: the link stays for the reader's return, within the holder's absence limit. */
    fun fieldLost(linkLoss: Boolean) {
        log(if (linkLoss) "field lost" else "deselected")
        holder.fieldLost()
    }

    override fun arm(card: HostCardUri.HostCard, onTraffic: () -> Unit, onEnd: (NfcPairingEnd) -> Unit) {
        armed.set(ArmedPairing(card, onTraffic, onEnd))
        nameToRoster()
    }

    /** Answer no OPEN with a pairing any more, and end the pairing an OPEN already opened for this arming: it
     * holds the slot and the device's static, and no frame may come to finish it. */
    override fun disarm() {
        val left = armed.getAndSet(null) ?: return
        nameToRoster()
        if (!left.state.compareAndSet(ARMED, LEFT)) return
        val opened = openedPairing?.takeIf { it.armed === left } ?: return
        val handoff = CompletableDeferred<Any?>()
        ports.releaseAsyncOnHandoff(handoff)
        holder.end("the pairing was left", which = { it === opened.endpoint }) { ended ->
            if (openedPairing === opened) openedPairing = null
            handoff.complete(ended?.slotOwner)
        }
    }

    /** Name this phone to the roster [arm] read, less the desktop a pairing is armed for: its OPEN then meets the
     * pairing, not a session the desktop may no longer hold. */
    private fun nameToRoster() = synchronized(rosterLock) {
        val read = roster ?: return@synchronized
        val repairing = armed.get()?.card?.staticPub
        val named = if (repairing == null) read.second else read.second.filterNot { it.contentEquals(repairing) }
        holder.arm(read.first, named)
    }

    private fun slotTakenElsewhere(): Boolean {
        val occupant = ports.slotOccupant() ?: return false
        return occupant !== ownSlot
    }

    private fun open(open: NfcOpen): NfcEndpoint? {
        ports.appPassword() ?: throw NfcRefusal(NfcApduGate.SW_NOT_FOUND, "the app is locked")
        ports.awaitPendingRelease()
        if (ports.slotBusy()) throw NfcRefusal(NfcApduGate.SW_CONDITIONS_REFUSED, "the slot is busy")
        // Borrowed again for the open itself: a password is never held across the wait.
        val pw = ports.appPassword() ?: throw NfcRefusal(NfcApduGate.SW_NOT_FOUND, "the app is locked")
        val pairing = armed.get()
        if (pairing != null && pairingAnswers(open, pairing.card, card)) return openPairing(pairing, pw)
        if (open.answeredStatic) return openSession(pw, open.desktopStatic)
        return null.also { log("no endpoint: the request names no desktop here") }
    }

    private fun decoy(): NfcEndpoint {
        val pw = ports.appPassword() ?: throw IllegalStateException("the app is locked")
        return ports.openDecoy(pw)
    }

    private fun openSession(pw: CharArray, desktopStatic: ByteArray): NfcEndpoint {
        val endpoint = ports.openSession(pw, desktopStatic)
            ?: throw NfcRefusal(NfcApduGate.SW_CONDITIONS_REFUSED, "the slot is busy")
        ownSlot = endpoint.slotOwner
        return endpoint
    }

    /** A pairing for the arming the OPEN matched, bound to its card, so it is confirmed here unasked under the
     * default name and reported once. */
    private fun openPairing(pairing: ArmedPairing, pw: CharArray): NfcEndpoint? {
        if (pairing.state.get() != ARMED) return null.also { log("no pairing: disarmed") }
        val link = ports.startPairing(pw, pairing.card)
            ?: throw NfcRefusal(NfcApduGate.SW_CONDITIONS_REFUSED, "the slot is busy")
        // Every frame the reader sends the pairing is traffic, as the OPEN that opened it is.
        val deliver: (ByteArray) -> Unit = { frame -> pairing.onTraffic(); link.deliver(frame) }
        val endpoint = NfcPairingEndpoint(
            link.handshake, deliver, link.take, { ports.releaseAsync(link.handshake) },
            takeConfirm = { pairing.state.compareAndSet(ARMED, CONFIRMING) },
            onSettled = { end ->
                val failed = (end as? NfcPairingEnd.Outcome)?.outcome?.takeIf { it !is SapPairingDriver.Outcome.Paired }
                if (failed != null) log.fault("the card's pairing failed: $failed")
                if (armed.compareAndSet(pairing, null)) nameToRoster()
                if (openedPairing?.armed === pairing) openedPairing = null
                pairing.onEnd(end)
            },
        )
        ownSlot = link.handshake
        val opened = OpenedPairing(pairing, endpoint)
        openedPairing = opened
        if (pairing.state.get() == LEFT) {
            // Left while it opened: the disarm may have read no opened pairing, so nothing else ends this one.
            if (openedPairing === opened) openedPairing = null
            ports.releaseAsync(link.handshake)
            return null.also { log("no pairing: disarmed while it opened") }
        }
        pairing.onTraffic()
        return endpoint
    }

    private companion object {
        const val ARMED = 0
        const val LEFT = 1
        const val CONFIRMING = 2
    }
}
