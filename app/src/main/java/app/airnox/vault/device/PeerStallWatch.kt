package app.airnox.vault.device

/** How long each operation waits on a silent desktop before the phone ends it: the desktop's own limit for that
 * phase plus a margin. */
enum class StallPhase(val limitMs: Long) {
    /** A QR pairing turn with no pairing message consumed. */
    QR_PAIRING(180_000L),

    /** The NFC pairing tap step with no reader OPEN. */
    NFC_TAP(120_000L),

    /** An NFC link with the phone on the reader and no command. */
    NFC_SILENT(30_000L),

    /** The card-free screen after "Share and sync" with no central connected. */
    SYNC_AFTER_GRANT(60_000L),

    /** A QR session with no message consumed and no reply sealed. */
    QR_SESSION(240_000L),

    /** A card-routed BLE responder with no central connected. */
    BLE_CARD_UNANSWERED(120_000L),

    /** A BLE link with no write from the central, the desktop's keepalive included. */
    BLE_LINK_SILENT(45_000L),

    /** A BLE session with no SAP message consumed. */
    BLE_SESSION_IDLE(240_000L),

    /** A BLE session whose central left with no goodbye. */
    BLE_DROPPED(60_000L),
}

/** The silence watch of one operation: [arm] starts a phase's window, [progress] restarts it, [pause] stops it.
 * The verdict comes from [nowMs], never from the timer, so a late timer fires late, never wrongly. */
internal class PeerStallWatch(
    private val nowMs: () -> Long,
    // Runs the block after the delay on the owner's thread and returns what cancels it; a tick owner passes a no-op.
    private val schedule: (Long, () -> Unit) -> () -> Unit,
    private val onStalled: (StallPhase) -> Unit,
    private val limitMs: (StallPhase) -> Long = StallPhase::limitMs,
) {
    private var phase: StallPhase? = null
    private var lastProgressMs = 0L
    private var paused = false
    private var fired = false
    private var ended = false
    // The live callback's ticket: a callback holding an older one is void, so a schedule that cannot cancel is safe.
    private var ticket = 0
    private var cancelPending: () -> Unit = {}

    /** Start [phase]'s window counted from [sinceMs] (now by default), replacing any window and lifting a pause;
     * inert once fired or ended. */
    fun arm(phase: StallPhase, sinceMs: Long = nowMs()) {
        if (fired || ended) return
        this.phase = phase
        paused = false
        lastProgressMs = sinceMs
        wake((sinceMs + limitMs(phase) - nowMs()).coerceAtLeast(0L))
    }

    /** The peer moved: the armed window restarts from now. Inert before [arm], while paused, and once latched. */
    fun progress() {
        if (fired || ended || paused || phase == null) return
        lastProgressMs = nowMs()
    }

    /** A person's decision owns the clock: nothing fires until the next [arm]. */
    fun pause() {
        if (fired || ended) return
        paused = true
        void()
    }

    /** The operation ended: the latch closes and nothing fires after this. */
    fun end() {
        ended = true
        void()
    }

    /** Decide from the clock: fires [onStalled] once when the armed window has run out. Returns whether it has fired. */
    fun check(): Boolean {
        if (fired || ended) return fired
        val current = phase ?: return false
        if (paused || nowMs() - lastProgressMs < limitMs(current)) return false
        fired = true
        void()
        onStalled(current)
        return true
    }

    // One callback at a time: progress only stamps the clock, and a callback that finds the window still open sleeps
    // for what is left of it.
    private fun wake(afterMs: Long) {
        void()
        val mine = ticket
        cancelPending = schedule(afterMs) wakeUp@{
            if (mine != ticket) return@wakeUp
            if (check() || paused) return@wakeUp
            val current = phase ?: return@wakeUp
            wake(lastProgressMs + limitMs(current) - nowMs())
        }
    }

    private fun void() {
        ticket++
        cancelPending()
        cancelPending = {}
    }
}
