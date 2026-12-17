package app.airnox.vault.ui.lock

import android.os.Bundle
import android.view.View
import androidx.fragment.app.Fragment
import app.airnox.vault.R
import app.airnox.vault.databinding.ScreenLockDeviceRequiredBinding
import app.airnox.vault.ui.components.HelpTopic

/** What the device-lock gate asks of its host: the system's security settings, where a screen lock is set. */
fun interface DeviceLockRequiredSeams {
    fun openSecuritySettings()
}

/** The device-lock gate (`screen_lock_device_required.xml`). The vault's hardware key may only exist once the
 * device has a secure screen lock, so a device without one cannot seal a wallet: onboarding waits here, with no
 * software fallback, and the host reads the lock again each time the app comes back. */
class DeviceLockRequiredFragment(private val seams: DeviceLockRequiredSeams) :
    Fragment(R.layout.screen_lock_device_required) {

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val binding = ScreenLockDeviceRequiredBinding.bind(view)
        binding.root.helpTopic = HelpTopic.LOCK_REQUIRED
        binding.openSecuritySettings.setOnClickListener { seams.openSecuritySettings() }
    }
}
