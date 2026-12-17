package app.airnox.vault.device

import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException

/** Stands a transport down from a session or pairing driver that is closed under it: by a LOCK or an unpair on
 * another thread ([OutboundFlush.retire]; a pairing driver retires its own in [SapPairingDriver.close]), or by its
 * own screen letting it go. */
class RetiredDriverFence {
    private val retired = AtomicBoolean(false)

    /** Whether the driver behind this fence has been retired. */
    val isRetired: Boolean get() = retired.get()

    /** The driver is about to be closed; from now on [call] stands down. */
    fun retire() {
        retired.set(true)
    }

    /** Runs [touch], or answers [stood] when the driver is retired or was closed under it. */
    inline fun <T> call(stood: T, touch: () -> T): T {
        if (isRetired) return stood
        return try {
            touch()
        } catch (e: IllegalStateException) {
            // A coroutine's cancellation is an IllegalStateException too, and it is never a stand-down.
            if (isRetired && e !is CancellationException) stood else throw e
        }
    }
}
