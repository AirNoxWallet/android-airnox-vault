package app.airnox.vault.ui.session

import androidx.annotation.VisibleForTesting
import java.util.EnumMap

/** The deadline of every request a responder holds, kept by the controller rather than the screen, so it runs
 * whether or not anything is drawn. A request must be OPENED (its screen shown) within [OPEN_BY_MS] of its
 * arrival; once opened, it has the decision window the screen reported ([ConfirmDeadline]). */
internal class HeldRequestWatch(private val announcer: HeldRequestAnnouncer) {

    private class Held(val token: Long, val arrivedAtMs: Long) {
        var openedAtMs: Long? = null
        var windowMs: Long = 0L
    }

    private val held = EnumMap<HeldKind, Held>(HeldKind::class.java)

    // The last token each slot ended, so a request still on the state after its end (a lock not yet landed, a decline
    // still in flight) is not adopted a second time.
    private val retired = EnumMap<HeldKind, Long>(HeldKind::class.java)

    /** Whether anything is held. */
    val holdsAny: Boolean get() = held.isNotEmpty()

    /** Report the token [kind]'s state holds at [nowMs], null for nothing: a new token is adopted (its clock
     * starts now) and announced; a token that went away ends as [HeldEnd.CLOSED]. */
    fun observe(kind: HeldKind, token: Long?, nowMs: Long) {
        val current = held[kind]
        if (current?.token == token) return
        if (current != null) finish(kind, current, HeldEnd.CLOSED)
        if (token == null || retired[kind] == token) return
        val adopted = Held(token, nowMs)
        held[kind] = adopted
        announcer.onHeld(kind, token, deadlineOf(adopted))
    }

    /** The screen for [token] was shown at [openedAtMs] with a window of [windowMs]: the first report counts. */
    fun opened(kind: HeldKind, token: Long, openedAtMs: Long, windowMs: Long) {
        val h = held[kind]?.takeIf { it.token == token && it.openedAtMs == null } ?: return
        h.openedAtMs = openedAtMs
        h.windowMs = windowMs
        announcer.onHeld(kind, token, deadlineOf(h))
    }

    /** Whether [kind]'s held request [token] has had its screen shown ([opened]); false for one not held. */
    fun wasOpened(kind: HeldKind, token: Long): Boolean = held[kind]?.takeIf { it.token == token }?.openedAtMs != null

    /** When [kind]'s held request is declined for want of an answer; null when nothing is held. */
    @VisibleForTesting
    fun deadlineAt(kind: HeldKind): Long? = held[kind]?.let(::deadlineOf)

    /** The held requests whose deadline has come at [nowMs], the signature first. */
    fun expired(nowMs: Long): List<Pair<HeldKind, Long>> =
        HeldKind.entries.mapNotNull { kind ->
            held[kind]?.takeIf { nowMs >= deadlineOf(it) }?.let { kind to it.token }
        }

    /** [token] ended for [why]; a token this slot no longer holds is ignored. */
    fun end(kind: HeldKind, token: Long, why: HeldEnd) {
        val h = held[kind]?.takeIf { it.token == token } ?: return
        finish(kind, h, why)
    }

    /** Everything held ended for [why]. */
    fun endAll(why: HeldEnd) {
        HeldKind.entries.forEach { kind -> held[kind]?.let { finish(kind, it, why) } }
    }

    private fun finish(kind: HeldKind, h: Held, why: HeldEnd) {
        held.remove(kind)
        retired[kind] = h.token
        announcer.onEnded(h.token, why)
    }

    private fun deadlineOf(h: Held): Long = deadline(h.arrivedAtMs, h.openedAtMs, h.windowMs)

    companion object {
        /** How long a request may wait to be opened, from its arrival. */
        const val OPEN_BY_MS: Long = 60_000L

        /** The deadline of a request that arrived at [arrivedAtMs] and was opened at [openedAtMs] (null: not yet). */
        fun deadline(arrivedAtMs: Long, openedAtMs: Long?, windowMs: Long): Long = when {
            openedAtMs == null -> arrivedAtMs + OPEN_BY_MS
            !ConfirmDeadline.isBounded(windowMs) -> Long.MAX_VALUE
            else -> openedAtMs + windowMs
        }
    }
}
