package app.airnox.vault.ui.lock

import android.os.Bundle
import android.os.SystemClock
import android.view.View
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.airnox.vault.R
import app.airnox.vault.databinding.ScreenLockBinding
import app.airnox.vault.ui.components.SecureWindow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The relock gate (`screen_lock.xml`): binds [LockController]'s state to the layout and hands it the typed
 * password as an array, emptying the field at once. */
class LockFragment(private val seams: LockSeams) : Fragment(R.layout.screen_lock) {

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        SecureWindow.hold(viewLifecycleOwner, requireActivity().window)
        val binding = ScreenLockBinding.bind(view)
        val controller = LockController(seams, viewLifecycleOwner.lifecycleScope, ElapsedRealtimeClock)

        binding.password.input.doAfterTextChanged { controller.passwordEdited(!it.isNullOrEmpty()) }
        binding.unlock.setOnClickListener { controller.unlock(binding.password.take()) }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                controller.started()
                controller.state.collect(binding::render)
            }
        }
    }
}

/** The device's monotonic clock, which the throttle's wait is measured on. */
private object ElapsedRealtimeClock : LockClock {
    override fun now(): Long = SystemClock.elapsedRealtime()
    override suspend fun pause(ms: Long) = delay(ms)
}

private fun ScreenLockBinding.render(state: LockState) {
    unlock.isEnabled = state.canUnlock
    unlock.setText(if (state.verifying) R.string.lock_unlocking else R.string.lock_unlock)
    val shown = state.outcome?.let { noticeOf(it) }
    UnlockOutcome.entries.forEach { outcome -> noticeOf(outcome)?.let { it.isVisible = it === shown } }
    noticeClearStorage.isVisible = state.wipeAdvised
    val wait = state.wait
    this.wait.isVisible = wait != null
    if (wait != null) this.wait.text = root.resources.getQuantityString(wordsOf(wait.unit), wait.count, wait.count)
}

/** The notice of each outcome: exhaustive, so a new outcome does not compile until it is given one or none. */
private fun ScreenLockBinding.noticeOf(outcome: UnlockOutcome): View? = when (outcome) {
    UnlockOutcome.WRONG_PASSWORD -> noticeWrongPassword
    UnlockOutcome.VAULT_UNAVAILABLE -> noticeVaultUnavailable
    UnlockOutcome.AUTH_ERROR -> noticeAuthError
    UnlockOutcome.OUT_OF_MEMORY -> noticeOutOfMemory
    UnlockOutcome.VAULT_DAMAGED -> noticeVaultDamaged
    UnlockOutcome.VAULT_OLD_FORMAT -> noticeVaultOldFormat
    UnlockOutcome.VAULT_KEY_LOST -> noticeVaultKeyLost
    // Opened: the gate goes. Cancelled: simply retryable. Throttled: the wait says it.
    UnlockOutcome.OPENED, UnlockOutcome.AUTH_CANCELLED, UnlockOutcome.THROTTLED -> null
}

private fun wordsOf(unit: WaitUnit): Int = when (unit) {
    WaitUnit.SECONDS -> R.plurals.lock_wait_seconds
    WaitUnit.MINUTES -> R.plurals.lock_wait_minutes
}
