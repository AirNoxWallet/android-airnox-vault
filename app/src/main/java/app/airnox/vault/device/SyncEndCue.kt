package app.airnox.vault.device

import app.airnox.vault.transport.SapSession
import app.airnox.vault.ui.notify.AttentionCues

/** The one "sync finished" cue of a session. Never over NFC, where the phone lies on the reader and a buzz would
 * move it off. [cue] must not block. */
internal class SyncEndCue(
    private val transport: SapSession.Transport,
    private val cue: () -> Unit = AttentionCues::syncFinished,
) {

    /** Whether the cue has fired; never on NFC. */
    var fired = false
        private set

    /** After a pump: [servedAddressBookRead] is read only until the cue has fired, and never on NFC. */
    fun afterPump(servedAddressBookRead: () -> Boolean) {
        if (fired || transport == SapSession.Transport.NFC || !servedAddressBookRead()) return
        fired = true
        cue()
    }
}
