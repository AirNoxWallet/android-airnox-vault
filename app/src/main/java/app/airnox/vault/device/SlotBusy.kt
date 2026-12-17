package app.airnox.vault.device

import app.airnox.vault.R
import app.airnox.vault.text.UiMessage
import kotlinx.coroutines.withTimeoutOrNull

/** Turns a busy refusal of the single link slot into a sentence that names the computer holding it. The name is
 * display only: nothing here authorizes on it. */
object SlotBusy {

    /** The refusal sentence for [occupant]. [resolveName] maps a session peer's static hex to the
     *  roster name the user knows it by, or null when the record is gone or unnamed. */
    fun describe(occupant: SapSessionManager.Occupant, resolveName: (String) -> String?): UiMessage =
        when (occupant) {
            SapSessionManager.Occupant.Pairing -> SessionParams.BUSY_PAIRING
            is SapSessionManager.Occupant.Session ->
                SessionParams.busyWith(resolveName(occupant.peerStaticHex))
            // The slot freed between the refusal and this question — rare, honest fallback.
            SapSessionManager.Occupant.Idle -> SessionParams.BUSY
        }

    /** The refusal line: asks [sessions] who holds the slot and names it from the roster. A roster that throws or
     * cannot be read in time still gives a sentence, without the name. */
    suspend fun line(sessions: SapSessionManager): UiMessage =
        withTimeoutOrNull(LINE_BOUND_MS) {
            val occupant = sessions.occupant()
            // The roster snapshot is taken HERE, in the suspend context, so the resolver handed to the
            // pure half stays an ordinary function over it.
            val peers = if (occupant is SapSessionManager.Occupant.Session) {
                runCatching { DeviceCoordinatorHolder.pairedPeers() }.getOrNull()
            } else {
                null
            }
            describe(occupant) { hex ->
                peers?.firstOrNull { StaticHex.encode(it.staticPub) == hex }
                    ?.name?.takeIf { it.isNotBlank() }
            }
        } ?: SessionParams.BUSY

    private const val LINE_BOUND_MS = 1_500L
}
