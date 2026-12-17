package app.airnox.vault.device

import android.os.Handler
import android.os.HandlerThread

/** The one background looper every BLE endpoint touch runs on, so the native endpoint keeps a single owner. Other
 * threads [post] and never wait, and no stall reaches the main looper. */
class SapDeviceLooper(name: String) : AutoCloseable {

    private val thread = HandlerThread(name).apply { start() }

    /** The handler the GATT peripheral marshals its callbacks onto. */
    val handler: Handler = Handler(thread.looper)

    /** Queues [block] on the drive thread. False means the looper is gone and the block will never run. It is
     * never run inline, because that would touch an endpoint from another thread. */
    fun post(block: () -> Unit): Boolean = handler.post(block)

    /** [post], [delayMs] from now. */
    fun postDelayed(delayMs: Long, block: () -> Unit): Boolean = handler.postDelayed(block, delayMs)

    /** Stop the thread once everything already queued has run. Production never calls this. */
    override fun close() {
        thread.quitSafely()
    }

    /** Wait, up to [ms], for this thread to actually FINISH; true when it has. `quitSafely()` refuses new work the
     * instant it is called and the thread goes on draining what is already queued — which can be an Argon2id
     * unseal, i.e. seconds. */
    fun awaitDead(ms: Long): Boolean {
        thread.join(ms)
        return !thread.isAlive
    }
}

/** The process-scoped [SapDeviceLooper], mirroring [SapSessionManagerHolder] for the slot it drives: one thread
 * for the life of the process, started on first use and never stopped. */
object SapDeviceLooperHolder {
    val looper: SapDeviceLooper by lazy { SapDeviceLooper("sap-device") }
}
