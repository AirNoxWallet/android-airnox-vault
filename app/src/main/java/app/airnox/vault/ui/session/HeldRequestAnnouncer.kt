package app.airnox.vault.ui.session

/** Which question a held request asks: a signature, or a look at an address. */
enum class HeldKind { SIGNATURE, VERIFY }

/** Why a held request stopped being held, as far as anything outside the session needs to know. */
enum class HeldEnd {
    /** Nobody opened or answered it in time: the device declined it (a signature) or cancelled it (a verify). */
    TIMED_OUT,

    /** The auto-lock time had passed while the app was away: the vault locked and the desktop heard "locked". */
    LOCKED,

    /** Anything else: answered, withdrawn by the desktop, the link or the screen gone. Nothing to tell anyone. */
    CLOSED,
}

/** What a responder controller tells the world about a held request, whether or not a screen draws it: [onHeld] on
 * adoption and again whenever its deadline moves (it was opened), [onEnded] exactly once per token. Called on the
 * drive thread; an implementation must not block it. */
interface HeldRequestAnnouncer {
    fun onHeld(kind: HeldKind, token: Long, deadlineAtMs: Long)
    fun onEnded(token: Long, why: HeldEnd)

    companion object {
        val NONE: HeldRequestAnnouncer = object : HeldRequestAnnouncer {
            override fun onHeld(kind: HeldKind, token: Long, deadlineAtMs: Long) = Unit
            override fun onEnded(token: Long, why: HeldEnd) = Unit
        }
    }
}

/** Whether the app must lock rather than keep a request held: the auto-lock time has passed while the app was
 * away. [due] is read on the drive thread on every tick that holds something; [lockNow] must not block it. [NEVER]
 * is the screens that are only ever served in the foreground. */
interface HeldRequestLock {
    fun due(nowMs: Long): Boolean
    fun lockNow()

    companion object {
        val NEVER: HeldRequestLock = object : HeldRequestLock {
            override fun due(nowMs: Long): Boolean = false
            override fun lockNow() = Unit
        }
    }
}
