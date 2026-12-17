package app.airnox.vault.wallet

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Holds the app password while the app is unlocked, so adding a wallet does not ask again; zeroed on a lock. A
 * reader of [appPassword] borrows it for one native call and never keeps it. */
object VaultSession {
    @Volatile
    private var held: CharArray? = null
    private val openState = MutableStateFlow(false)

    /** Whether a password is held; moves with every [open] and [close]. */
    val opened: StateFlow<Boolean> = openState.asStateFlow()

    val appPassword: CharArray? get() = held

    val isOpen: Boolean get() = held != null

    /** Counts the opens, so a close decided before a later open can leave that open alone ([closeIf]). */
    @Volatile
    var epoch: Long = 0L
        private set

    /** Take [password] as the session's; a password held before is wiped first. */
    fun open(password: CharArray) {
        epoch++
        val previous = held
        held = password
        if (previous !== password) previous?.fill('\u0000')
        openState.value = true
    }

    /** Wipe and drop the password. */
    fun close() {
        held?.fill('\u0000')
        held = null
        openState.value = false
    }

    /** [close], unless an [open] came after [epoch] was read; returns whether it closed. */
    fun closeIf(epoch: Long): Boolean {
        if (epoch != this.epoch) return false
        close()
        return true
    }
}
