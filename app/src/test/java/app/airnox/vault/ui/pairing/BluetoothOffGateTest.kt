package app.airnox.vault.ui.pairing

import android.app.Activity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import app.airnox.vault.transport.RadioReadiness
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Bluetooth-off gate, with no radio and no composition. Only a radio that is off offers "Enable Bluetooth": a
 * phone with no Bluetooth, or one that cannot advertise, has nothing to enable. */
class BluetoothOffGateTest {

    /** A radio the test moves by hand, counting how often it was asked. */
    private class Radio(var now: RadioReadiness) {
        var reads = 0
        fun probe(): RadioReadiness {
            reads++
            return now
        }
    }

    private class Owner : LifecycleOwner {
        // Unsafe = no main-thread check: the JVM suite has no main looper to be on.
        val registry: LifecycleRegistry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle get() = registry
    }

    private val lines = mutableListOf<String>()

    private fun gate(radio: Radio) = BluetoothOffGateState(probe = radio::probe, log = { lines += it })

    // ---- The rule ----------------------------------------------------------------------------------------

    @Test
    fun onlyARadioThatIsOffIsOfferedTheButton() {
        assertTrue(BluetoothOffRule.offersEnable(RadioReadiness.OFF))
        // Nothing to enable on either of these: the screen keeps its line, with no button under it.
        assertFalse("a phone with no Bluetooth", BluetoothOffRule.offersEnable(RadioReadiness.ABSENT))
        assertFalse("a stack that cannot advertise", BluetoothOffRule.offersEnable(RadioReadiness.NO_ADVERTISER))
        assertFalse("a usable radio", BluetoothOffRule.offersEnable(RadioReadiness.USABLE))
    }

    @Test
    fun theScreensOwnActionsAreHiddenExactlyWhileTheButtonIsUp() {
        assertFalse("\"Scan again\" beside \"Enable Bluetooth\"", BluetoothOffRule.showsScreenActions(RadioReadiness.OFF))
        for (r in RadioReadiness.entries) {
            assertEquals("$r", !BluetoothOffRule.offersEnable(r), BluetoothOffRule.showsScreenActions(r))
        }
    }

    // ---- Where the button goes ----

    @Test
    fun aPressWithThePermissionsHeldAsksTheSystemAndWithoutThemAsksForThemFirst() {
        assertEquals(EnableRoute.REQUEST_ENABLE, BluetoothOffRule.onPress(permissionsHeld = true))
        assertEquals(EnableRoute.ASK_PERMISSIONS, BluetoothOffRule.onPress(permissionsHeld = false))
    }

    @Test
    fun aRefusedPermissionOpensTheBluetoothSettingsAndAGrantAsksTheSystem() {
        val advertise = "android.permission.BLUETOOTH_ADVERTISE"
        val connect = "android.permission.BLUETOOTH_CONNECT"
        assertEquals(
            EnableRoute.REQUEST_ENABLE,
            BluetoothOffRule.afterPermissionAnswer(mapOf(advertise to true, connect to true)),
        )
        // Refused, even in part: the enable request cannot be made, and the settings page is where the radio can
        // still be switched on — the screen is read again when the user comes back.
        assertEquals(
            EnableRoute.OPEN_SETTINGS,
            BluetoothOffRule.afterPermissionAnswer(mapOf(advertise to true, connect to false)),
        )
        assertEquals(
            EnableRoute.OPEN_SETTINGS,
            BluetoothOffRule.afterPermissionAnswer(mapOf(advertise to false, connect to false)),
        )
        // An interrupted request answers with nothing: nothing was granted.
        assertEquals(EnableRoute.OPEN_SETTINGS, BluetoothOffRule.afterPermissionAnswer(emptyMap()))
    }

    // ---- The re-check ------------------------------------------------------------------------------------

    @Test
    fun theGateReadsTheRadioWhenItIsBuilt() {
        assertEquals(RadioReadiness.OFF, gate(Radio(RadioReadiness.OFF)).readiness)
        assertEquals(RadioReadiness.ABSENT, gate(Radio(RadioReadiness.ABSENT)).readiness)
    }

    @Test
    fun aResumeReadsTheRadioAgainAndNothingElseInTheLifecycleDoes() {
        val radio = Radio(RadioReadiness.OFF)
        val gate = gate(radio)
        val owner = Owner()
        gate.attach(owner.registry)
        owner.registry.currentState = Lifecycle.State.RESUMED
        assertEquals(RadioReadiness.OFF, gate.readiness)

        // The user turned Bluetooth on in Settings. Leaving the app is a pause and a stop; neither is the screen
        // coming back, and the answer must not move on them.
        radio.now = RadioReadiness.USABLE
        owner.registry.currentState = Lifecycle.State.STARTED
        owner.registry.currentState = Lifecycle.State.CREATED
        assertEquals(RadioReadiness.OFF, gate.readiness)
        assertTrue(BluetoothOffRule.offersEnable(gate.readiness))

        // ...and the return is a resume: the button goes.
        owner.registry.currentState = Lifecycle.State.RESUMED
        assertEquals(RadioReadiness.USABLE, gate.readiness)
        assertFalse(BluetoothOffRule.offersEnable(gate.readiness))
    }

    @Test
    fun theEnableDialogsAnswerIsCheckedAgainstTheAdapterNotBelieved() {
        // The adapter is the authority, not the dialog's result code: a "no" can be followed by the user turning
        // the radio on from the quick settings, and a "yes" can land before the stack is up.
        val radio = Radio(RadioReadiness.OFF)
        val gate = gate(radio)

        radio.now = RadioReadiness.USABLE
        gate.enableRequestAnswered(Activity.RESULT_CANCELED)
        assertEquals(RadioReadiness.USABLE, gate.readiness)

        radio.now = RadioReadiness.OFF
        gate.enableRequestAnswered(Activity.RESULT_OK)
        assertEquals("a yes on a radio that is still coming up keeps the button", RadioReadiness.OFF, gate.readiness)
    }

    @Test
    fun aRadioBroadcastReadsTheRadioAgain() {
        // The quick-settings toggle: the app never leaves the screen, so no resume comes. The radio's own
        // broadcast is the only signal, and it must reach the gate.
        val radio = Radio(RadioReadiness.OFF)
        val gate = gate(radio)
        radio.now = RadioReadiness.USABLE
        gate.radioChanged()
        assertEquals(RadioReadiness.USABLE, gate.readiness)
    }

    @Test
    fun aDetachedGateNoLongerListens() {
        val radio = Radio(RadioReadiness.OFF)
        val gate = gate(radio)
        val owner = Owner()
        val detach = gate.attach(owner.registry)
        owner.registry.currentState = Lifecycle.State.RESUMED
        detach()
        val before = radio.reads

        radio.now = RadioReadiness.USABLE
        owner.registry.currentState = Lifecycle.State.STARTED
        owner.registry.currentState = Lifecycle.State.RESUMED
        assertEquals("a gate that outlived its screen still read the adapter", before, radio.reads)
        assertEquals(RadioReadiness.OFF, gate.readiness)
    }

    @Test
    fun eachChangeIsLoggedWithWhatCausedItAndASteadyRadioIsNot() {
        val radio = Radio(RadioReadiness.OFF)
        val gate = gate(radio)
        gate.radioChanged()
        assertTrue("nothing changed, nothing to say: $lines", lines.none { it.contains("->") })

        radio.now = RadioReadiness.USABLE
        gate.radioChanged()
        val change = lines.single { it.contains("->") }
        assertTrue(change, change.contains("OFF -> USABLE"))
        assertTrue(change, change.contains("radio"))
    }
}
