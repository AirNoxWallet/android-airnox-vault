package app.airnox.vault.crypto

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import androidx.annotation.VisibleForTesting
import app.airnox.vault.wallet.KeyBackingLevel
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.KeyStoreException
import java.security.ProviderException
import javax.crypto.AEADBadTagException
import javax.crypto.BadPaddingException
import javax.crypto.Cipher
import javax.crypto.IllegalBlockSizeException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec

/** The base of the device-bound hardware-key envelopes that need no user authentication: one fail-closed key
 * lifecycle and the AES-256-GCM seal. A wrap makes a key only when no document is [sealedOnDisk]. */
abstract class HardwareKekEnvelope(
    private val alias: String,
    private val label: String,
    private val sealedOnDisk: (() -> Boolean)?,
    private val preferStrongBox: Boolean = true,
) : HardwareEnvelope {

    override fun wrap(plaintext: ByteArray): ByteArray {
        val cipher = try {
            Cipher.getInstance(TRANSFORM).apply { init(Cipher.ENCRYPT_MODE, getOrCreateKey()) }
        } catch (e: GeneralSecurityException) {
            throw HardwareEnvelopeLockedException("$label KEK unusable for wrap", e)
        } catch (e: ProviderException) {
            // Unchecked keystore/daemon fault (or the fail-closed key-gen) — NOT a GeneralSecurityException.
            throw HardwareEnvelopeLockedException("$label KEK unusable for wrap", e)
        }
        val iv = cipher.iv
        require(iv.size == GCM_IV_BYTES) { "$label envelope: unexpected IV length ${iv.size}" }
        val header = ByteArray(HEADER_BYTES).also { it[0] = VERSION; System.arraycopy(iv, 0, it, 1, GCM_IV_BYTES) }
        val ct = try {
            cipher.updateAAD(header) // bind version||iv so a header flip is a tag mismatch, not a mis-decrypt
            cipher.doFinal(plaintext)
        } catch (e: GeneralSecurityException) {
            // An encrypt cannot fail on tag verification; any failure here is a key/keystore fault -> retry.
            throw HardwareEnvelopeLockedException("$label wrap failed (key unusable)", e)
        } catch (e: ProviderException) {
            throw HardwareEnvelopeLockedException("$label wrap failed (key unusable)", e)
        }
        return header + ct
    }

    /** Only a proven bad tag or a malformed blob is corrupt. Every other fault is
     * [HardwareEnvelopeLockedException], to be retried and never archived, because archiving is destructive. */
    override fun unwrap(wrapped: ByteArray): ByteArray {
        require(wrapped.isNotEmpty() && wrapped[0] == VERSION) {
            "$label envelope: unrecognized format (version ${wrapped.firstOrNull()})"
        }
        // A valid seal is at least version(1) + iv(12) + tag(16); a shorter blob is malformed (CORRUPT), caught
        // here BEFORE any key use so its classification is deterministic across devices (not the provider's).
        require(wrapped.size >= HEADER_BYTES + GCM_TAG_BYTES) { "$label envelope: blob shorter than a valid seal" }
        val iv = wrapped.copyOfRange(1, HEADER_BYTES)
        val cipher = try {
            Cipher.getInstance(TRANSFORM)
                .apply { init(Cipher.DECRYPT_MODE, loadKey(), GCMParameterSpec(GCM_TAG_BITS, iv)) }
        } catch (e: KeyPermanentlyInvalidatedException) {
            throw HardwareEnvelopeLockedException("$label KEK invalidated (lock-screen change)", e)
        } catch (e: GeneralSecurityException) {
            throw HardwareEnvelopeLockedException("$label KEK unusable for unwrap", e)
        } catch (e: ProviderException) {
            throw HardwareEnvelopeLockedException("$label KEK unusable for unwrap", e)
        }
        return try {
            cipher.updateAAD(wrapped, 0, HEADER_BYTES) // authenticate version||iv
            cipher.doFinal(wrapped, HEADER_BYTES, wrapped.size - HEADER_BYTES)
        } catch (e: AEADBadTagException) {
            throw e // CORRUPT: tampered / truncated ciphertext — propagate for the archive path.
        } catch (e: BadPaddingException) {
            throw e // CORRUPT: a non-AEAD integrity failure — same archive path.
        } catch (e: IllegalBlockSizeException) {
            // A key-unusable failure can surface here wrapping a KeyStoreException. A genuine bad tag was
            // handled above, so classify this as LOCKED (retry), never corrupt.
            throw HardwareEnvelopeLockedException("$label unwrap failed (key unusable)", e)
        } catch (e: ProviderException) {
            // Unchecked keystore/daemon fault during decrypt -> retry, never archive a possibly-healthy file.
            throw HardwareEnvelopeLockedException("$label unwrap failed (key unusable)", e)
        }
    }

    /** The hardware level actually backing the key: StrongBox preferred, TEE accepted, never software. Reads only
     * key metadata. */
    @VisibleForTesting
    fun keyBackingLevel(): KeyBackingLevel = backingLevelOf(getOrCreateKey())

    /** Remove the KEK. Used to fail closed on a non-hardware-backed key (see [generateKey]) and by destructive
     *  tests to force regeneration under the current policy; module-internal (no public reset surface). */
    internal fun deleteKey() {
        KeyStore.getInstance(PROVIDER).apply { load(null) }.deleteEntry(alias)
    }

    /** Whether the KEK exists; reads only the keystore's alias list. */
    internal fun hasKey(): Boolean = KeyStore.getInstance(PROVIDER).apply { load(null) }.containsAlias(alias)

    /** The key an unwrap opens with, from [read] by [KeystoreKeyReads.readOrNull]'s rule; throws
     * [HardwareEnvelopeLockedException] only when every read missed. Blocking. */
    @VisibleForTesting
    internal fun keyForUnwrap(read: () -> SecretKey?, pause: (Long) -> Unit): SecretKey =
        KeystoreKeyReads.readOrNull(read, pause)
            ?: throw HardwareEnvelopeLockedException("$label KEK missing at every read; cannot open the sealed document on this device")

    /** The key a wrap seals under: [read] by [KeystoreKeyReads.keyOrNew]'s rule, a new one from [generate] only
     * when no document is [sealedOnDisk]; throws [HardwareEnvelopeLockedException] when every read missed while
     * one is, since a new key would leave every such document unopenable. */
    @VisibleForTesting
    internal fun keyForWrap(read: () -> SecretKey?, pause: (Long) -> Unit, generate: () -> SecretKey): SecretKey {
        val sealed = sealedOnDisk ?: return read() ?: generate()
        return KeystoreKeyReads.keyOrNew(read, pause, sealed, generate)
            ?: throw HardwareEnvelopeLockedException("$label KEK missing at every read while a document is sealed under it")
    }

    private fun loadKey(): SecretKey = keyForUnwrap({ readEntry() }, Thread::sleep)

    private fun getOrCreateKey(): SecretKey =
        keyForWrap({ readEntry() }, Thread::sleep) { generateKey(strongBox = preferStrongBox) }

    // One read through a freshly loaded keystore instance.
    private fun readEntry(): SecretKey? =
        (KeyStore.getInstance(PROVIDER).apply { load(null) }.getEntry(alias, null) as? KeyStore.SecretKeyEntry)?.secretKey

    private fun generateKey(strongBox: Boolean): SecretKey {
        val spec = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUnlockedDeviceRequired(true) // usable only while unlocked; NO per-use auth (a load/bump must not prompt)
            .apply { if (strongBox) setIsStrongBoxBacked(true) }
            .build()
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        val key = try {
            generator.init(spec)
            generator.generateKey()
        } catch (e: StrongBoxUnavailableException) {
            // The TEE fallback: still a hardware-wrapped key, not a security bypass.
            if (strongBox) return generateKey(strongBox = false) else throw e
        }
        // Fail closed: AndroidKeyStore does not guarantee hardware backing on every device, and a software key could
        // be brute-forced off the device.
        val level = backingLevelOf(key)
        if (!level.secure) {
            deleteKey()
            throw KeyStoreException("$label KEK is not hardware-backed (level=$level); refusing a software-backed key")
        }
        return key
    }

    /** Classify where [key]'s material lives, fail-closed: only a proven secure level is [KeyBackingLevel.secure].
     *  Reads metadata only; no auth, no key material. */
    private fun backingLevelOf(key: SecretKey): KeyBackingLevel {
        val info = SecretKeyFactory.getInstance(key.algorithm, PROVIDER)
            .getKeySpec(key, KeyInfo::class.java) as KeyInfo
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

    private companion object {
        private const val PROVIDER = "AndroidKeyStore"
        private const val TRANSFORM = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
        private const val GCM_IV_BYTES = 12
        private const val GCM_TAG_BYTES = 16 // 128-bit tag; a valid GCM ciphertext is never shorter than this
        private const val HEADER_BYTES = 1 + GCM_IV_BYTES // version(1) || iv(12) — bound as AAD
        private const val VERSION: Byte = 1 // self-describing format byte; layout: version(1) || iv(12) || ct||tag
    }
}
