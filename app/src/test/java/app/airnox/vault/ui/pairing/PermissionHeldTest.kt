package app.airnox.vault.ui.pairing

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When the host re-reads a permission it only watches ([PermissionOnResume]). This decides whether the phone is
 * FINDABLE: the card-free responder runs only while the arming rule says the Bluetooth permission is held, and the
 * rule reads that answer through here. */
class PermissionHeldTest {

    private var granted = false
    private val reads = AtomicInteger(0)
    private var seen: Boolean? = null

    private val owner = object : LifecycleOwner {
        override val lifecycle: Lifecycle get() = error("not read")
    }

    private fun watch() = PermissionOnResume(
        read = {
            reads.incrementAndGet()
            granted
        },
        onRead = { seen = it },
    )

    private fun PermissionOnResume.deliver(vararg events: Lifecycle.Event) = events.forEach { onStateChanged(owner, it) }

    @Test
    fun aGrantMadeWithoutLeavingTheAppIsSeenOnTheNextResume() {
        val watch = watch()
        assertEquals("a permission that is not held must not read as held", false, seen)

        // The grant lands, and nothing should be noticed yet: the instant between the tap and the dialog closing.
        granted = true
        assertEquals("the answer is cached between resumes", false, seen)

        // ...and the dialog closes, which is a RESUME and nothing else.
        watch.deliver(Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_RESUME)
        assertEquals("the grant was never noticed; this phone stays findable to nobody", true, seen)
    }

    @Test
    fun theAnswerIsNotReReadOnEveryFrame() {
        // It is a syscall: read once when built, then on resumes only. No other event reads it.
        val watch = watch()
        val afterFirstRead = reads.get()
        assertEquals(1, afterFirstRead)
        watch.deliver(
            Lifecycle.Event.ON_CREATE,
            Lifecycle.Event.ON_START,
            Lifecycle.Event.ON_PAUSE,
            Lifecycle.Event.ON_STOP,
            Lifecycle.Event.ON_ANY,
        )
        assertEquals("an event other than a resume re-read the permission", afterFirstRead, reads.get())
    }

    @Test
    fun aRevocationIsSeenToo() {
        // The other direction: the user goes to system settings and takes the permission away. A phone that went on
        // advertising on a revoked permission would be asking the stack to kill its peripheral out from under it.
        granted = true
        val watch = watch()
        assertTrue(seen == true)

        granted = false
        watch.deliver(Lifecycle.Event.ON_STOP, Lifecycle.Event.ON_START, Lifecycle.Event.ON_RESUME)
        assertFalse("a revoked permission still read as held", seen == true)
    }
}
