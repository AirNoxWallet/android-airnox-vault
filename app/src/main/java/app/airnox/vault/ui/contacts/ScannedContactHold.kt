package app.airnox.vault.ui.contacts

import app.airnox.vault.wallet.ScannedContact

/** The contact the Scan tab read, on its way to the address book, whose controller takes it once. A later read replaces
 * one not yet taken; the host drops it on a lock. Memory only, and no secret: an address and the words a code carried
 * for it. Main thread. */
class ScannedContactHold {
    private var held: ScannedContact? = null

    fun put(contact: ScannedContact) {
        held = contact
    }

    /** The held contact, which is then no longer held; null when there is none. */
    fun take(): ScannedContact? = held.also { held = null }
}
