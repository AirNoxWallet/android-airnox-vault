package app.airnox.vault.wallet

import android.annotation.SuppressLint
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import androidx.annotation.VisibleForTesting
import app.airnox.vault.crypto.KeystoreKeyReads
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.KeyStoreException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec

/** Where the seed key's raw material lives. It must always be in secure hardware: [STRONGBOX] is preferred,
 * [TRUSTED_ENVIRONMENT] accepted, software never. */
enum class KeyBackingLevel(val secure: Boolean) {
    STRONGBOX(true),
    TRUSTED_ENVIRONMENT(true),
    SECURE_HARDWARE_UNSPECIFIED(true),
    SOFTWARE(false),
}

/** The seed's hardware envelope: the native password-sealed frame wrapped under a device-bound AES-256-GCM key.
 * The key needs a strong biometric or the device credential, and opens for [UNLOCK_AUTH_WINDOW_S] seconds. */
object SwksHardwareEnvelope {
    /** How long one authentication keeps the seed key open: the boot unlock opens every hot wallet inside it. */
    const val UNLOCK_AUTH_WINDOW_S = 30

    /** Who opens that window on API 30+: a strong biometric or the device credential (KeyProperties.AUTH_* bits). */
    @SuppressLint("InlinedApi") // compile-time ints, read only on API 30+
    const val UNLOCK_AUTHENTICATORS = KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL

    /** The windowed key's keystore alias. A device test points it at a throwaway alias, so the key it creates and
     * deletes is never the one that seals this phone's wallets. */
    @VisibleForTesting
    internal var alias = "airnox.swks.kek.window"
    private const val PROVIDER = "AndroidKeyStore"
    private const val TRANSFORM = "AES/GCM/NoPadding"
    private const val GCM_TAG_BITS = 128
    private const val GCM_IV_BYTES = 12

    // Self-describing format byte, so a format or key change is DETECTED rather than mis-decrypted. Layout:
    // version(1) || iv(12) || ct||tag, the header bound as GCM AAD. Version 3 is the windowed key's.
    private const val VERSION: Byte = 3
    private const val HEADER_BYTES = 1 + GCM_IV_BYTES

    // The earlier per-use key's format byte: an envelope this app knows it cannot open.
    private const val EARLIER_VERSION: Byte = 2

    /** True when [wrapped] is this envelope's format, checked before any prompt or key use. */
    fun isCurrent(wrapped: ByteArray): Boolean = wrapped.size > HEADER_BYTES && wrapped[0] == VERSION

    /** True when [wrapped] carries the earlier per-use key's format byte; an empty, damaged or newer blob does not. */
    fun isEarlier(wrapped: ByteArray): Boolean = wrapped.isNotEmpty() && wrapped[0] == EARLIER_VERSION

    /** Create the windowed key if it is missing, before any prompt, so a device that cannot hold it fails first.
     * [hasSealed]: an envelope of this format is on disk, so a key missing at every read is a [KeyLostException]
     * and is never replaced (a new key would orphan every such envelope). Blocking. */
    fun prepareKey(hasSealed: Boolean) {
        getOrCreateKey(hasSealed)
    }

    /** Wrap [frame] under the key [prepareKey] made ready; never creates one. Throws UserNotAuthenticatedException
     * outside the window and [KeyLostException] when the key is missing at every read. Blocking. */
    fun wrap(frame: ByteArray): ByteArray =
        sealWith(Cipher.getInstance(TRANSFORM).apply { init(Cipher.ENCRYPT_MODE, loadKey()) }, frame)

    /** The windowed key is taken as gone: missing at every re-read (a keystore fault that persists reads the same), or
     * invalidated by the platform (as when the screen lock is removed). Only the recovery phrases restore the wallets.
     * A key missing while envelopes are sealed under it is this too, and is never replaced by a new one. */
    class KeyLostException(message: String, cause: Throwable? = null) : GeneralSecurityException(message, cause)

    /** Unwrap a version-3 [wrapped] under the windowed key. Throws UserNotAuthenticatedException outside the window,
     * IllegalArgumentException for another format, and [KeyLostException] for a missing or invalidated key. Blocking. */
    fun unwrap(wrapped: ByteArray): ByteArray {
        val iv = headerIv(wrapped)
        val cipher = Cipher.getInstance(TRANSFORM)
        try {
            cipher.init(Cipher.DECRYPT_MODE, loadKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
        } catch (e: KeyPermanentlyInvalidatedException) {
            throw KeyLostException("SWKS-M key invalidated; the vault cannot be opened on this device", e)
        }
        return openWith(cipher, wrapped)
    }

    /** Seal [frame] with an encrypt [cipher] as `version || iv || ct`, the header as AAD. Any AES-GCM Cipher. */
    @VisibleForTesting
    internal fun sealWith(cipher: Cipher, frame: ByteArray): ByteArray {
        val iv = cipher.iv
        require(iv.size == GCM_IV_BYTES) { "envelope: unexpected IV length ${iv.size}" }
        val header = byteArrayOf(VERSION) + iv
        cipher.updateAAD(header)
        return header + cipher.doFinal(frame)
    }

    /** Open [wrapped] with a decrypt [cipher] initialised with its IV, the header as AAD. */
    @VisibleForTesting
    internal fun openWith(cipher: Cipher, wrapped: ByteArray): ByteArray {
        cipher.updateAAD(wrapped, 0, HEADER_BYTES)
        return cipher.doFinal(wrapped, HEADER_BYTES, wrapped.size - HEADER_BYTES)
    }

    /** The IV of [wrapped] once its format byte is this envelope's and it is long enough; IllegalArgumentException
     * else. */
    @VisibleForTesting
    internal fun headerIv(wrapped: ByteArray): ByteArray {
        require(wrapped.isNotEmpty() && wrapped[0] == VERSION) {
            "envelope: unrecognized format (version ${wrapped.firstOrNull()})"
        }
        require(wrapped.size > HEADER_BYTES) { "envelope: wrapped blob too short" }
        return wrapped.copyOfRange(1, HEADER_BYTES)
    }

    /** The hardware level actually backing the key, read from its metadata without user authentication: StrongBox
     * or TEE, never software. */
    @VisibleForTesting
    fun keyBackingLevel(): KeyBackingLevel = backingLevelOf(getOrCreateKey(hasSealed = false))

    private fun infoOf(key: SecretKey): KeyInfo =
        SecretKeyFactory.getInstance(key.algorithm, PROVIDER).getKeySpec(key, KeyInfo::class.java) as KeyInfo

    /** Classify where [key]'s material lives (see [KeyBackingLevel]), fail-closed: only a proven secure
     * level maps to a [KeyBackingLevel.secure] value. Reads metadata only; no auth, no key material. */
    private fun backingLevelOf(key: SecretKey): KeyBackingLevel {
        val info = infoOf(key)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            when (info.securityLevel) {
                KeyProperties.SECURITY_LEVEL_STRONGBOX -> KeyBackingLevel.STRONGBOX
                KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT -> KeyBackingLevel.TRUSTED_ENVIRONMENT
                KeyProperties.SECURITY_LEVEL_UNKNOWN_SECURE -> KeyBackingLevel.SECURE_HARDWARE_UNSPECIFIED
                else -> KeyBackingLevel.SOFTWARE // SOFTWARE or UNKNOWN -> not trusted (fail-closed)
            }
        } else {
            // Pre-31 the platform exposes only a boolean; StrongBox and TEE are indistinguishable here.
            @Suppress("DEPRECATION")
            if (info.isInsideSecureHardware) KeyBackingLevel.SECURE_HARDWARE_UNSPECIFIED else KeyBackingLevel.SOFTWARE
        }
    }

    /** Remove the windowed key. Used to fail closed on a non-hardware-backed key (see [generateKey]); module-internal
     * (no public reset surface). */
    internal fun deleteKey() {
        KeyStore.getInstance(PROVIDER).apply { load(null) }.deleteEntry(alias)
    }

    private fun loadKey(): SecretKey = readKey({ readEntry() }, Thread::sleep)

    /** The key from [read] by [KeystoreKeyReads.readOrNull]'s rule; [KeyLostException] only when every read is null.
     * Blocking. */
    @VisibleForTesting
    internal fun readKey(read: () -> SecretKey?, pause: (Long) -> Unit): SecretKey =
        KeystoreKeyReads.readOrNull(read, pause)
            ?: throw KeyLostException("SWKS-M key missing at every read; the vault cannot be opened on this device")

    /** The key [read] finds by [KeystoreKeyReads.keyOrNew]'s rule: a new key from [generate] only if [hasSealed] is
     * false, else [KeyLostException]: a null read never proves there is no key to keep. Blocking. */
    @VisibleForTesting
    internal fun keyOrNew(read: () -> SecretKey?, pause: (Long) -> Unit, hasSealed: Boolean, generate: () -> SecretKey): SecretKey =
        KeystoreKeyReads.keyOrNew(read, pause, { hasSealed }, generate)
            ?: throw KeyLostException("SWKS-M key missing at every read while envelopes are sealed under it")

    // One read through a freshly loaded keystore instance.
    private fun readEntry(): SecretKey? =
        (KeyStore.getInstance(PROVIDER).apply { load(null) }.getEntry(alias, null) as? KeyStore.SecretKeyEntry)?.secretKey

    private fun getOrCreateKey(hasSealed: Boolean): SecretKey =
        keyOrNew({ readEntry() }, Thread::sleep, hasSealed) { generateKey(strongBox = true) }

    /** The windowed key's spec under [alias]: AES-256-GCM, non-exportable, usable only while the device is
     * unlocked, and USER-AUTH bound for [UNLOCK_AUTH_WINDOW_S] seconds after a strong biometric or the device
     * credential (API 30+; below, after any secure lock screen authentication). */
    @VisibleForTesting
    internal fun keySpec(alias: String, strongBox: Boolean): KeyGenParameterSpec =
        KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUnlockedDeviceRequired(true)
            .setUserAuthenticationRequired(true)
            .setInvalidatedByBiometricEnrollment(true) // the platform default; a no-op on a key with a window
            .apply {
                if (strongBox) setIsStrongBoxBacked(true)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    setUserAuthenticationParameters(UNLOCK_AUTH_WINDOW_S, UNLOCK_AUTHENTICATORS)
                } else {
                    @Suppress("DEPRECATION")
                    setUserAuthenticationValidityDurationSeconds(UNLOCK_AUTH_WINDOW_S)
                }
            }
            .build()

    /** The windowed key under its alias ([keySpec]), StrongBox first, then the TEE; a software key is refused. */
    private fun generateKey(strongBox: Boolean): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        val key = try {
            generator.init(keySpec(alias, strongBox))
            generator.generateKey()
        } catch (e: StrongBoxUnavailableException) {
            // The TEE fallback: still a hardware-wrapped key, not a security bypass.
            if (strongBox) return generateKey(strongBox = false) else throw e
        }
        // Fail closed: AndroidKeyStore does not guarantee hardware backing on every device, and a software key could
        // be brute-forced off the device. Reject it rather than seal the vault under a weaker key.
        val level = backingLevelOf(key)
        if (!level.secure) {
            deleteKey()
            throw KeyStoreException("SWKS-M key is not hardware-backed (level=$level); refusing a software-backed vault key")
        }
        return key
    }
}
