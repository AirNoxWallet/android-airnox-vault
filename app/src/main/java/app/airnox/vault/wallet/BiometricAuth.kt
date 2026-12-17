package app.airnox.vault.wallet

import android.os.Build
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

/** Raised when the user cancels the prompt or the biometric/credential authentication errors out. */
class BiometricAuthException(val code: Int, message: String) : Exception(message)

/** True for the deliberate user-cancel error codes, as opposed to a real fault (lockout, no biometric,
 * hardware unavailable, ...). Lets callers retry silently on a cancel but surface a real error. */
fun isUserCancel(code: Int): Boolean =
    code == BiometricPrompt.ERROR_USER_CANCELED ||
        code == BiometricPrompt.ERROR_NEGATIVE_BUTTON ||
        code == BiometricPrompt.ERROR_CANCELED

/** Runs a BiometricPrompt with no CryptoObject: a strong biometric or, on API 30+, the device credential. Its
 * success opens the seed key's window ([SwksHardwareEnvelope.UNLOCK_AUTH_WINDOW_S]), so the envelope's crypto
 * follows at once. */
suspend fun authenticateUser(
    activity: FragmentActivity,
    title: String,
    subtitle: String,
    negativeText: String,
): Unit = suspendCancellableCoroutine { cont ->
    val prompt = BiometricPrompt(
        activity,
        ContextCompat.getMainExecutor(activity),
        object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                cont.resume(Unit)
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                cont.resumeWithException(BiometricAuthException(errorCode, errString.toString()))
            }
            // onAuthenticationFailed = one non-matching attempt; the prompt stays up for retry - no-op.
        },
    )

    val info = BiometricPrompt.PromptInfo.Builder()
        .setTitle(title)
        .setSubtitle(subtitle)
        .setAllowedAuthenticators(allowedAuthenticators())
        .apply {
            // A negative button is required exactly when device credential is NOT an allowed authenticator
            // (below API 30 the strong-biometric-or-credential pair is unsupported, so the prompt is biometric-only).
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) setNegativeButtonText(negativeText)
        }
        .build()

    prompt.authenticate(info)
    cont.invokeOnCancellation { prompt.cancelAuthentication() }
}

/** Closes a prompt that a recreated [activity] restored from the host it replaces: the restored prompt answers a
 * caller that went with that host, so nothing would ever take it down. */
fun dismissPromptLeftByRecreation(activity: FragmentActivity) {
    val ignored = object : BiometricPrompt.AuthenticationCallback() {}
    BiometricPrompt(activity, ContextCompat.getMainExecutor(activity), ignored).cancelAuthentication()
}

private fun allowedAuthenticators(): Int =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL
    } else {
        BiometricManager.Authenticators.BIOMETRIC_STRONG
    }
