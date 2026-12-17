package app.airnox.vault.ui.components

import androidx.annotation.StringRes
import app.airnox.vault.R

/** A help topic: the long explanation a screen keeps off the glass, shown in [HelpSheet]. */
enum class HelpTopic(@StringRes val title: Int, @StringRes val body: Int) {
    /** Settings: why a dimmer code backing scans better. */
    QR_BACKING(R.string.help_qr_backing_title, R.string.help_qr_backing_body),

    /** Settings: how long a frame of an animated code stays on the screen, and when to change it. */
    QR_FRAME_TIME(R.string.help_qr_frame_time_title, R.string.help_qr_frame_time_body),

    /** Settings: what opening a wallet asks for, and how the seeds are sealed on this phone. */
    UNLOCK(R.string.help_unlock_title, R.string.help_unlock_body),

    /** The device-lock gate: why a wallet needs a screen lock first. */
    LOCK_REQUIRED(R.string.help_lock_required_title, R.string.help_lock_required_body),

    /** A wallet's detail: what deleting it takes away. */
    WALLET_DELETE(R.string.help_wallet_delete_title, R.string.help_wallet_delete_body),

    /** The master key: what its fingerprint and wallet id identify, and what this phone never exports. */
    MASTER_KEY(R.string.help_master_key_title, R.string.help_master_key_body),

    /** Onboarding: what the app password protects, and the rules it is judged by. */
    APP_PASSWORD(R.string.help_app_password_title, R.string.help_app_password_body),

    /** Onboarding: why unlocking always asks for the biometric or screen lock, and what a new biometric does. */
    DEVICE_UNLOCK(R.string.help_device_unlock_title, R.string.help_device_unlock_body),

    /** The signing confirm: where what it shows comes from, and what it cannot know. */
    SIGNING(R.string.help_signing_title, R.string.help_signing_body),

    /** The address check: what to compare, and what each answer tells the desktop. */
    VERIFY_ADDRESS(R.string.help_verify_address_title, R.string.help_verify_address_body),

    /** A request the device cannot read or show: why there is no Accept, and what to do when it repeats. */
    REQUEST_UNREADABLE(R.string.help_request_unreadable_title, R.string.help_request_unreadable_body),

    /** The card-free responder: how paired desktops find this phone, and what closing the app does. */
    FINDABLE(R.string.help_findable_title, R.string.help_findable_body),

    /** Sharing wallets after pairing: what a desktop sees, and when a change reaches it. */
    WALLET_SHARING(R.string.help_wallet_sharing_title, R.string.help_wallet_sharing_body),
}
