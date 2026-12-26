package app.airnox.vault.device

import androidx.annotation.VisibleForTesting
import app.airnox.vault.crypto.SapFingerprint
import app.airnox.vault.diag.Log
import app.airnox.vault.journal.ActionJournals
import app.airnox.vault.journal.JournalOutcome
import app.airnox.vault.journal.JournalSink
import app.airnox.vault.transport.HostCardUri
import app.airnox.vault.transport.SapPairingSession
import app.airnox.vault.transport.SapSession
import app.airnox.vault.ui.session.JournalParty
import app.airnox.vault.ui.session.SessionJournal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Admits at most one live session or pairing at a time and owns its lifetime. Exactly one instance per process
 * ([SapSessionManagerHolder]): two would admit two endpoints over one replay floor. */
class SapSessionManager(
    private val gate: DeviceGate,
    // Where each session's journal hooks write: the app's journal, or a test's.
    private val journal: () -> JournalSink? = { ActionJournals.journal },
) {

    /** What occupies the single slot, so a refusal can name it. [Session.peerStaticHex] is display and routing
     * only. */
    sealed interface Occupant {
        data object Idle : Occupant
        data object Pairing : Occupant
        data class Session(val peerStaticHex: String) : Occupant
    }

    /** Serializes every transition and [pump]. Lock order: this, then the [DeviceCoordinatorHolder]'s. Calling
     * back into this class from inside the holder would deadlock. */
    private val mutex = Mutex()
    private var active: SapSessionDriver? = null
    private var pairing: SapPairingDriver? = null

    /** How the transport serving [active] pushes out what that session sealed — see [OutboundFlush]. It is
     *  the session's, not the manager's: it is taken with the slot and dropped with it, so a flush can never
     *  reach a transport that is no longer serving the driver it would push for. */
    private var activeFlush: OutboundFlush? = null

    /** Whether the single slot is free. Every roster change not made by the session itself has to check it. A
     * session that has ended does not occupy it. */
    suspend fun isIdle(): Boolean = mutex.withLock { activeIsSpent() && pairing == null }

    /** What currently occupies the slot, with the identity a refusal message needs (see [Occupant]). */
    suspend fun occupant(): Occupant = mutex.withLock {
        when {
            pairing != null -> Occupant.Pairing
            !activeIsSpent() -> Occupant.Session(active!!.peerStaticHex())
            else -> Occupant.Idle
        }
    }

    /** What holds the slot (the pairing or the live session's driver), read WITHOUT WAITING: null when the slot is
     * free, and null too while a transition holds the lock, since a caller that cannot wait (an NFC answer on the
     * main thread) then lets the open itself decide. */
    fun occupantNow(): Any? {
        if (!mutex.tryLock()) return null
        try {
            return pairing ?: active?.takeUnless { activeIsSpent() }
        } finally {
            mutex.unlock()
        }
    }

    /** Frees the slot only if [owned] is the exact occupant this caller put there, so a late release cannot close
     * somebody else's session. */
    suspend fun release(owned: Any): Boolean = mutex.withLock {
        val p = pairing
        if (p != null && p === owned) {
            pairing = null // cleared FIRST, like closeActive: a throwing close must still free the slot
            p.close()
            return@withLock true
        }
        val a = active
        if (a != null && a === owned) {
            active = null
            activeFlush = null
            a.close()
            return@withLock true
        }
        false
    }

    /** Begin a PAIRING and take the single slot. Returns null if the slot is BUSY — refused, never queued, for the
     * same reason a session is. */
    suspend fun startPairing(
        appPassword: CharArray,
        transport: SapPairingSession.Transport,
        maxFramePayload: Int,
        maxMessageSize: Int,
        card: HostCardUri.HostCard? = null,
    ): SapPairingDriver? = mutex.withLock {
        if (!activeIsSpent() || pairing != null) return@withLock null // BUSY
        active?.close()
        active = null
        val driver = SapPairingDriver.open(gate, appPassword, transport, maxFramePayload, maxMessageSize, card)
        pairing = driver
        driver
    }

    /** The in-progress pairing, or null when none. Single-owner, like [activeDriver]. */
    @VisibleForTesting
    suspend fun activePairing(): SapPairingDriver? = mutex.withLock { pairing }

    /** The current session's driver, or null when none was ever opened. Single-owner: whoever holds it drives it,
     * and it must not be retained past a [closeActive] or a re-[open] — both close it, after which its next call
     * fails loud rather than acting on a dead session. */
    @VisibleForTesting
    suspend fun activeDriver(): SapSessionDriver? = mutex.withLock { active }

    /** Whether a live session or a pairing holds the slot: what [open] and [startPairing] refuse as BUSY. */
    suspend fun isBusy(): Boolean = mutex.withLock { !activeIsSpent() || pairing != null }

    /** Whether the slot is available: empty, or holding a spent session that can be reaped. */
    private fun activeIsSpent(): Boolean = active?.phase()?.isTerminal() ?: true

    /** Opens a session for the paired static [connectedStatic] and takes the single slot. Null if the slot is busy
     * (refused, never queued); every other failure throws, because a silent refusal would look like a broken
     * transport. */
    suspend fun open(
        appPassword: CharArray,
        connectedStatic: ByteArray,
        transport: SapSession.Transport,
        schemaMin: Int,
        schemaMax: Int,
        maxFramePayload: Int,
        maxMessageSize: Int,
        outboundFlush: OutboundFlush? = null,
    ): SapSessionDriver? = mutex.withLock {
        if (!activeIsSpent() || pairing != null) return@withLock null // BUSY — refused, never queued
        // Reap a spent predecessor now that its slot is genuinely being reused: any frames it still held
        // have had their chance to be flushed, and leaving the native endpoint alive would leak it.
        active?.close()
        active = null
        activeFlush = null

        // Read before the endpoint opens: a cancellation while the roster is awaited then leaves nothing to release.
        val name = peerName(connectedStatic)
        val session = gate.openSession(
            appPassword, connectedStatic, transport, schemaMin, schemaMax, maxFramePayload, maxMessageSize,
        )
        val party = JournalParty(SapFingerprint.of(connectedStatic), name, transport)
        val driver = SapSessionDriver(session, connectedStatic, gate, SessionJournal(party, journal), transport)
        active = driver
        // LAST and defaulted: a transport that cannot carry a frame on the way down from a lock (the debug TCP
        // bridge) passes nothing. QR passes one that carries nothing either, since its desktop must scan a carousel
        // the lock takes away, and only stands its screen down.
        activeFlush = outboundFlush
        driver
    }

    /** Drives the active session one round: drain, then persist. A roster write failure propagates. Serialized
     * with [open] and [closeForLock], so a drive cannot land in the middle of a teardown. */
    suspend fun pump(): Int = mutex.withLock { active?.pump() ?: 0 }

    /** Drive the session ONLY if [owned] is still the slot's occupant; 0 otherwise. */
    suspend fun pump(owned: Any): Int = mutex.withLock {
        val a = active
        if (a != null && a === owned) a.pump() else 0
    }

    /** End the active session and free the slot. */
    @VisibleForTesting
    suspend fun closeActive(): Boolean = mutex.withLock {
        val pairingDriver = pairing
        if (pairingDriver != null) {
            pairing = null // cleared FIRST, so a close that throws still frees the slot rather than wedging it
            pairingDriver.close()
            return@withLock true
        }
        val driver = active ?: return@withLock false
        active = null
        activeFlush = null
        driver.close()
        true
    }

    /** Abandons a held request and ends the session for a device lock; returns whether one was live. The slot is
     * released under [mutex]; the flush and the close run outside it, because a flush calls back into [pump]. */
    suspend fun closeForLock(): Boolean {
        // PHASE ONE — under the lock: seal the answer, give up the slot, and carry the driver out. A pairing holds
        // the device's Noise static in native secure memory for its whole life, and its confirm would throw on a
        // roster that is being torn down — so a lock ends it too, not just a session.
        val handed: Pair<SapSessionDriver, OutboundFlush?> = mutex.withLock {
            val pairingDriver = pairing
            if (pairingDriver != null) {
                pairing = null
                runCatching { pairingDriver.close() }.onFailure(::sweepFailed)
                return true
            }
            val driver = active ?: return false
            active = null
            val flush = activeFlush
            activeFlush = null
            // BOTH held questions: a signature, and an address held for the person to compare. Left out, a held
            // verification died with the session and its desktop read "the session ended", never "locked".
            runCatching { driver.journal.heldEnded(driver, driver, JournalOutcome.APP_LOCKED) }.onFailure(::sweepFailed)
            runCatching { driver.abandonPending(SapSession.FailReason.WALLET_LOCKED) }.onFailure(::sweepFailed)
            runCatching { driver.abandonPendingVerify(SapSession.FailReason.WALLET_LOCKED) }.onFailure(::sweepFailed)
            driver to flush
        }
        val (driver, flush) = handed
        flushAndClose(driver, flush, OutboundFlush.Cause.LOCK)
        return true
    }

    /** Ends the live session of the peer whose static is [peerStatic] and runs [block] (the roster write of a
     * user's unpair) before the slot can be taken again; returns what [block] returned, or null with nothing run
     * while a pairing or ANOTHER peer's live session holds the slot. */
    suspend fun <T : Any> endAndThen(peerStatic: ByteArray, block: suspend () -> T): T? {
        var ended: SapSessionDriver? = null
        var endedFlush: OutboundFlush? = null
        try {
            return mutex.withLock {
                if (pairing != null) return@withLock null
                val driver = active
                if (driver != null && !activeIsSpent()) {
                    if (driver.peerStaticHex() != StaticHex.encode(peerStatic)) return@withLock null
                    active = null
                    ended = driver
                    endedFlush = activeFlush
                    activeFlush = null
                    runCatching { driver.journal.heldEnded(driver, driver, JournalOutcome.ABANDONED) }
                        .onFailure(::sweepFailed)
                    runCatching { driver.abandonPending(SapSession.FailReason.BUSY) }.onFailure(::sweepFailed)
                    runCatching { driver.abandonPendingVerify(SapSession.FailReason.BUSY) }.onFailure(::sweepFailed)
                    runCatching { driver.sealGoodbye() }.onFailure(::sweepFailed)
                }
                block()
            }
        } finally {
            ended?.let { flushAndClose(it, endedFlush, OutboundFlush.Cause.UNPAIR) }
        }
    }

    // The half of a teardown that runs outside [mutex]: push what the driver sealed, retire the transport's touch of
    // it for [cause], then close it. A BLE flush bridges back into [pump], so it must never run under the lock.
    private suspend fun flushAndClose(driver: SapSessionDriver, flush: OutboundFlush?, cause: OutboundFlush.Cause) {
        try {
            // Always, not only when something was abandoned: the queue can also hold a sealed answer. Contained,
            // because an exception here would leave the endpoint, and the device's identity, open.
            runCatching { flush?.flush() }
        } finally {
            // BEFORE the close: a transport touch that loses the race to it then reads a retired fence, not a crash.
            runCatching { flush?.retire(cause) }
            driver.close()
        }
    }

    // The roster's name for [connectedStatic], for the journal; empty when the gate keeps no directory or it is unread.
    private suspend fun peerName(connectedStatic: ByteArray): String {
        val directory = gate as? PeerDirectory ?: return ""
        val peers = runCatching { directory.pairedPeers() }
            .onFailure { if (it is CancellationException) throw it }
            .getOrNull() ?: return ""
        return peers.firstOrNull { it.staticPub.contentEquals(connectedStatic) }?.name.orEmpty()
    }
}

// A teardown's sweep goes on past a step that throws; the class name says which failure it was, nothing more.
private fun sweepFailed(e: Throwable) {
    Log.w("SapSessionManager", "a teardown sweep step failed: ${e.javaClass.simpleName}")
}
