package app.airnox.vault.device

import app.airnox.vault.diag.StepLog
import app.airnox.vault.ui.session.SessionJournal
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** The card's half of the NFC link as [NfcLinkHolder] drives it: `transport.NfcCardLink` in production. */
interface NfcCardPort {
    /** Answer one link command (CLA 80), status word included. */
    fun respond(capdu: ByteArray): ByteArray

    /** The OPEN taken since the last call, or null. Only the latest counts. */
    fun takeOpen(): NfcOpen?

    /** The next frame the reader wrote on link [generation], or null (none, or the link was replaced). */
    fun takeInbound(generation: Int): ByteArray?

    /** Queue a frame for the reader on link [generation]; false (dropped) when that link was replaced. */
    fun queueOutbound(generation: Int, frame: ByteArray): Boolean

    /** Name this phone ([phoneStatic], null: to no one) to each desktop of [paired] on the next OPEN. */
    fun setRoster(phoneStatic: ByteArray?, paired: List<ByteArray>)

    /** A SELECT reached the app: until a GET presents the link's id (or an OPEN starts a new link), the card
     * refuses WRITE and GET, so only the reader that opened the link resumes it. */
    fun selected(): ByteArray

    /** Whether [request] (an OPEN's body) holds the pairing slot of the host card [token] and [pk] name, under
     * [challenge]: the card the phone scanned, its desktop asking for the pairing. */
    fun requestNames(request: ByteArray, challenge: ByteArray, token: ByteArray, pk: ByteArray): Boolean

    /** End link [generation] if it is still the current one: what either side queued is dropped, and its WRITE and
     * GET are answered with [sw] until the next OPEN. */
    fun retire(generation: Int, sw: Int): Boolean

    /** The phone cannot serve the pairing link [generation]'s reader started: the card answers that reader's WRITE
     * and GET `6A88` until the next OPEN, and changes nothing else. */
    fun refusePairing(generation: Int): Boolean
}

/** An OPEN the card took: its link [generation]; whether its blind [request] held a slot for a desktop of the
 * roster ([answeredStatic], answered with a blind hint; any other got a decoy) and that desktop's static (zeros
 * for none); and the [challenge] the card resolved it under, against which a pairing slot is matched later. */
class NfcOpen(
    val generation: Int,
    val desktopStatic: ByteArray,
    val answeredStatic: Boolean,
    val challenge: ByteArray,
    val request: ByteArray,
)

/** The SAP endpoint the holder opened for one link: a session through the slot in production. */
interface NfcEndpoint {
    fun deliverInbound(frame: ByteArray)

    /** Drive the endpoint over what was delivered; the messages consumed. */
    fun pump(): Int

    fun takeOutbound(): ByteArray?

    /** Answer a held signature or verification at once, for want of a person to ask. True when one was answered. */
    fun refuseHeld(): Boolean

    /** The seam a held signature is answered through, or null (a pairing). Drive thread only, as every call here. */
    val signing: SigningSeam? get() = null

    /** The seam a held address verification is answered through, or null (a pairing). */
    val verifying: VerifySeam? get() = null

    /** The session's journal hooks, which [signing] and [verifying] answers write through; null for a pairing. */
    val journal: SessionJournal? get() = null

    /** Whether a signature or an address waits on a person here. */
    fun holdsQuestion(): Boolean = false

    /** Whether its handshake refused the desktop: a pairing's first message, from a desktop that dropped this
     * phone, or a fourth handshake message it could not read. */
    fun refusedPairing(): Boolean = false

    /** The endpoint has ended (closed, unpaired, failed): it serves nothing more. */
    fun isSpent(): Boolean

    /** Whether it ended by failing, for the log alone. A pairing answers false: its own end says what failed. */
    fun failed(): Boolean = false

    /** Give the slot back. Idempotent. */
    fun release()

    /** What holds the slot for this endpoint (its driver), or null; a release of it waits on nothing else. */
    val slotOwner: Any? get() = null
}

/** Who puts what a session endpoint holds in front of a person and relays the answer (`ui.session.NfcHeldRequests`
 * in production). Drive thread only. [NONE] asks no one, so whatever an endpoint holds is refused at once. */
interface NfcHeldHost {
    /** After each turn of [endpoint]: whether a person is asked what it holds; false has it refused at once. */
    fun turn(endpoint: NfcEndpoint): Boolean

    /** [endpoint] is being released: nothing it held can be answered any more. */
    fun ended(endpoint: NfcEndpoint)

    companion object {
        val NONE: NfcHeldHost = object : NfcHeldHost {
            override fun turn(endpoint: NfcEndpoint): Boolean = false
            override fun ended(endpoint: NfcEndpoint) = Unit
        }
    }
}

/** An opener's refusal: the link gets no endpoint, not even a decoy, and its next WRITE or GET is answered [sw]. */
class NfcRefusal(val sw: Int, message: String) : Exception(message)

/** Opens the endpoint for the link [open] began: a session for a desktop the phone named itself to, a pairing for
 * the desktop whose card the app armed one for, or null when nothing here answers it (the link then gets a
 * [decoy]). */
interface NfcEndpointOpener {
    fun open(open: NfcOpen): NfcEndpoint?

    /** An endpoint for a link nothing here serves that answers as a session does: frames and up to three handshake
     * messages it cannot read are dropped in silence, and a fourth or a pairing's first message is refused
     * (`6A88`), so the reader cannot tell it from a match by its words. */
    fun decoy(open: NfcOpen): NfcEndpoint
}

/** The phone's NFC link, outliving every HCE service instance (Android binds the service per field activation, and
 * the session must survive a field drop). An endpoint ended by a first message it cannot read is refused from then
 * on (`6A88`), the decoy's included. */
class NfcLinkHolder(
    private val card: NfcCardPort,
    private val opener: NfcEndpointOpener,
    private val post: (() -> Unit) -> Boolean,
    private val log: StepLog,
    private val trace: ((String) -> Unit)? = null,
    private val nanos: () -> Long = System::nanoTime,
    private val postDelayed: (Long, () -> Unit) -> Boolean = { _, _ -> false },
    private val absenceLimitMs: Long = ABSENCE_LIMIT_MS,
    private val heldHost: NfcHeldHost = NfcHeldHost.NONE,
    // The silence check's timer: the same drive-thread timer in production, a test's own recorder.
    private val silenceDelayed: (Long, () -> Unit) -> Boolean = postDelayed,
    private val silenceLimitMs: Long = StallPhase.NFC_SILENT.limitMs,
) {
    private val servicePending = AtomicBoolean(false)

    /** The link whose session ended with its last frames queued, or 0: the next SELECT retires it. */
    private val endedLink = AtomicInteger(0)

    // Drive thread only.
    private var generation = 0
    private var endpoint: NfcEndpoint? = null
    private var presence = 0 // moved by every command and field loss: an absence check that finds it moved is void
    private var away = false // the field went and no command came since
    private var pumpOwed = false // the last turn stopped pumping at its cap
    private var silence: PeerStallWatch? = null // the live link's wait for its reader's next command

    /** Answer one link command and have the drive thread move what it changed. */
    fun respond(capdu: ByteArray): ByteArray = card.respond(capdu).also { schedule() }

    /** Name this phone to [paired] desktops from the next OPEN on. */
    fun arm(phoneStatic: ByteArray, paired: List<ByteArray>) = card.setRoster(phoneStatic, paired)

    /** Name this phone to no one and end the link's endpoint: the app stopped serving. [done] as for [end]. */
    fun disarm(done: (NfcEndpoint?) -> Unit = {}) {
        card.setRoster(null, emptyList())
        end("the phone stopped serving", which = { true }, done = done)
    }

    /** The reader's field went away. Unless a command comes within [absenceLimitMs], the link's endpoint ends and
     * its slot is given back: a desktop closed, or a phone carried off, must not hold the phone's one link. */
    fun fieldLost() {
        val queued = post {
            away = true
            if (!checkAbsence(++presence)) log("field lost: no absence check")
        }
        if (!queued) log("field lost: the drive thread is gone")
    }

    /** Move what the endpoint sealed outside a command (a person's answer) to the card. */
    fun flush() {
        val queued = post {
            silence?.progress() // the answer gets a whole limit to go out
            service(command = false)
            if (away && endpoint != null && !checkAbsence(++presence)) log("flush: no absence check")
        }
        if (!queued) log.fault("flush: the drive thread is gone")
    }

    /** A SELECT came: the card wants the link's id before any other command of it. A link whose session ended,
     * kept only for its last frames, is retired first, so the reader that comes back and presents its id is
     * refused (`6986`) and opens a new link instead of resuming one nothing serves. */
    fun selected(): ByteArray {
        val ended = endedLink.getAndSet(0)
        if (ended != 0 && runCatching { card.retire(ended, SW_NO_LINK) }.getOrDefault(false)) {
            log("link $ended: retired at a SELECT, its session having ended")
        }
        return card.selected()
    }

    /** A command the card does not see (the SELECT) still says the reader is there. */
    fun fieldPresent() {
        post { presence++; away = false }
    }

    /** End the link's endpoint if [which] picks it, as a disarm ends any (its slot given back, its link retired);
     * [done] hears the endpoint it ended, or null. */
    fun end(why: String, which: (NfcEndpoint) -> Boolean, done: (NfcEndpoint?) -> Unit) {
        val queued = post {
            val ep = endpoint
            if (ep != null && which(ep)) {
                drop(why)
                done(ep)
            } else {
                done(null)
            }
        }
        if (!queued) {
            log("end: the drive thread is gone")
            done(null)
        }
    }

    companion object {
        /** A reader that stays away this long has left: the link's endpoint ends. */
        const val ABSENCE_LIMIT_MS = 30_000L

        /** The card's word for a WRITE or GET with no link behind it. */
        const val SW_NO_LINK = 0x6986

        /** The pump rounds one drive turn runs before it yields the thread. */
        const val MAX_PUMPS_PER_TURN = 64
    }

    private fun checkAbsence(mine: Int): Boolean = postDelayed(absenceLimitMs) {
        if (presence != mine) return@postDelayed
        val ep = endpoint
        if (ep != null && runCatching { ep.holdsQuestion() }.getOrDefault(false)) {
            log("link $generation: the reader is away while a person decides; the link waits")
            if (checkAbsence(mine)) return@postDelayed
        }
        drop("the reader stayed away", SW_NO_LINK)
    }

    private fun schedule() {
        if (!servicePending.compareAndSet(false, true)) return
        if (!post { servicePending.set(false); service() }) {
            servicePending.set(false)
            log.fault("the drive thread is gone; the link is not served")
        }
    }

    /** One drive-thread turn: take a new link, then move frames both ways; a [command] marks the reader present.
     * Never throws. */
    internal fun service(command: Boolean = true) {
        val started = if (trace != null) nanos() else 0L
        var inbound = 0
        var pumped = 0
        var outbound = 0
        if (command) {
            presence++
            away = false
            silence?.progress()
        }
        try {
            card.takeOpen()?.let { begin(it) }
            val ep = endpoint
            if (ep == null) {
                // No endpoint for this link: what the reader wrote has no reader here.
                while (card.takeInbound(generation) != null) inbound++
                return
            }
            while (true) {
                ep.deliverInbound(card.takeInbound(generation) ?: break)
                inbound++
            }
            if (inbound > 0 || pumpOwed) {
                pumpOwed = false
                var pumps = 0
                while (true) {
                    val served = ep.pump()
                    if (served <= 0) break
                    pumped += served
                    if (++pumps == MAX_PUMPS_PER_TURN) {
                        // An endpoint still serving after this many rounds gives the drive thread back (a disarm or a
                        // new OPEN queued behind this turn runs first) and is pumped again in a turn of its own.
                        pumpOwed = true
                        if (!post { service(command = false) }) {
                            log.fault("the drive thread is gone; the link is not served")
                        }
                        break
                    }
                }
            }
            if (!heldHost.turn(ep) && ep.refuseHeld()) log("a held signature or verification was refused: no one to ask")
            while (true) {
                val frame = ep.takeOutbound() ?: break
                if (!card.queueOutbound(generation, frame)) break
                outbound++
            }
            if (ep.isSpent()) {
                if (ep.refusedPairing()) {
                    // A handshake the endpoint refused (a pairing's first message, from a desktop that dropped this
                    // phone, or a fourth message it could not read, on a session or a decoy alike): the card's refusal
                    // stays its word, the presented id included.
                    refusePairing("the endpoint refused its first message")
                    drop("the first message was refused", refuseWith = null)
                } else {
                    // Not refused yet: its last frames are still queued for the reader, until the next SELECT.
                    endedLink.set(generation)
                    if (ep.failed()) log.fault("link $generation: the session failed")
                    drop("the session ended", refuseWith = null)
                }
            }
        } catch (t: Throwable) {
            log.fault("the link's endpoint failed", t)
            drop("a failed endpoint", SW_NO_LINK)
        } finally {
            if (trace != null && inbound + pumped + outbound > 0) {
                val took = (nanos() - started) / 1000
                val endpointPart = if (endpoint == null) " (no endpoint)" else ""
                trace.invoke("drive turn$endpointPart: in $inbound, pumped $pumped, out $outbound, $took us")
            }
        }
    }

    private fun begin(open: NfcOpen) {
        drop("a new link", refuseWith = null, replaced = true)
        generation = open.generation
        pumpOwed = false
        val opening = if (trace != null) nanos() else 0L
        val opened = try {
            opener.open(open)
        } catch (r: NfcRefusal) {
            log("link ${open.generation}: refused: ${r.message}")
            retire(r.sw)
            return
        } catch (t: Throwable) {
            log.fault("link ${open.generation}: the endpoint did not open", t)
            null
        }
        endpoint = opened ?: try {
            opener.decoy(open)
        } catch (t: Throwable) {
            log.fault("link ${open.generation}: the decoy did not open", t)
            retire(SW_NO_LINK)
            return
        }
        log("link ${open.generation}: ${if (opened != null) "endpoint" else "decoy"} open")
        watchSilence()
        trace?.invoke("link ${open.generation}: opening took ${(nanos() - opening) / 1000} us")
    }

    /** Release the endpoint. Unless a new OPEN [replaced] it, with a [refuseWith] the card answers the link's
     * WRITE and GET with that word from now on, its queues dropped. */
    private fun drop(why: String, refuseWith: Int? = SW_NO_LINK, replaced: Boolean = false) {
        val ep = endpoint ?: return
        endpoint = null
        silence?.end()
        silence = null
        log("link $generation: endpoint released ($why)")
        runCatching { heldHost.ended(ep) }
        runCatching { ep.release() }
        if (!replaced) retire(refuseWith)
    }

    /** Start the live link's silence check: a reader on the field with no command for [silenceLimitMs] has left. */
    private fun watchSilence() {
        silence?.end()
        silence = PeerStallWatch(
            nowMs = { nanos() / 1_000_000L },
            schedule = { ms, block ->
                if (!silenceDelayed(ms, block)) log("no silence check: the drive thread is gone")
                ({})
            },
            onStalled = { silent() },
            limitMs = { silenceLimitMs },
        ).also { it.arm(StallPhase.NFC_SILENT) }
    }

    // A reader away is the absence check's, and a person deciding holds the link: either waits another limit.
    private fun silent() {
        val ep = endpoint ?: return
        if (away || runCatching { ep.holdsQuestion() }.getOrDefault(false)) {
            watchSilence()
            return
        }
        drop("the reader stayed silent", SW_NO_LINK)
    }

    /** The card answers this link's reader `6A88` from now on: a Scan on the phone serves it. */
    private fun refusePairing(why: String) {
        val refused = runCatching { card.refusePairing(generation) }.getOrDefault(false)
        log.fault("link $generation: the pairing is refused ($why)${if (refused) "" else ": the link was replaced"}")
    }

    private fun retire(refuseWith: Int?) {
        if (refuseWith != null) runCatching { card.retire(generation, refuseWith) }
    }
}
