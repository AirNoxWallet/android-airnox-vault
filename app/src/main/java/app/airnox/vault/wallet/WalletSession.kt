package app.airnox.vault.wallet

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import app.airnox.vault.crypto.SeedKeystore
import java.util.concurrent.atomic.AtomicLong

/** The unlocked wallets, held in secure native memory. [open] decrypts a seed once, every derivation reuses it
 * there, and it never crosses into Kotlin. A lock wipes them all. */
object WalletSession {
    init {
        System.loadLibrary("airnox_vault")
    }

    /** Serializes [open] only — see the note there. Private so no caller can widen it. */
    private val openLock = Any()

    /** Bumped by [closeAll] — the relock signal. [open] samples it around the decrypt so a relock that OVERTAKES
     * an in-flight open cannot leave that open's seed resident. */
    private val relockEpoch = AtomicLong(0)

    /** Moves whenever the set of open wallets may have changed: an open that landed, a close, a relock. */
    var openGeneration by mutableIntStateOf(0)
        private set

    /** Opens an unlocked session for [walletId] from its inner [frame] and the app [password]. Only WRONG_PASSWORD
     * tested the password, so no other outcome may be counted as a wrong attempt. */
    fun openResult(walletId: String, password: CharArray, frame: ByteArray): SeedKeystore.UnsealResult =
        // The native set is fully self-serializing, so this monitor is NOT needed for correctness. It serializes OPENS
        // only, so N concurrent unlocks never each run an Argon2id at once (an OOM hazard on a low-RAM device), and
        // does NOT cover close / closeAll / isOpen: relock must never queue behind an in-flight decrypt.
        synchronized(openLock) {
            val epoch = relockEpoch.get()
            val result = SeedKeystore.UnsealResult.of(nativeOpen(walletId, password, frame))
            val opened = result == SeedKeystore.UnsealResult.OPENED
            if (opened && relockEpoch.get() != epoch) {
                // A RELOCK OVERTOOK THIS OPEN: [closeAll] ran while the decrypt was in flight, so its clear happened
                // BEFORE this session landed. Drop it and report it not opened. Enforced HERE because every caller
                // opens from a coroutine the relock itself CANCELS, so a check after the return could be skipped.
                nativeClose(walletId)
                SeedKeystore.UnsealResult.OVERTAKEN
            } else {
                if (opened) openGeneration++
                result
            }
        }

    /** [openResult] as a yes or no: true iff the session is open. */
    fun open(walletId: String, password: CharArray, frame: ByteArray): Boolean =
        openResult(walletId, password, frame) == SeedKeystore.UnsealResult.OPENED

    fun isOpen(walletId: String): Boolean = nativeIsOpen(walletId)

    /** Close [walletId]'s session (zeroizes its native seed). No-op if not open. */
    fun close(walletId: String) {
        nativeClose(walletId)
        openGeneration++
    }

    /** Close every open session (relock / lock-now / shutdown): zeroizes all native seeds. This is THE relock
     * signal — it bumps [relockEpoch] first, so an [open] already in flight sees it and drops its own result
     * rather than landing a seed into a locked app. */
    fun closeAll() {
        relockEpoch.incrementAndGet()
        nativeCloseAll()
        openGeneration++
    }

    /** Derive the encoded address for each mhda urn in [urns], returning a parallel list. */
    fun deriveAddresses(walletId: String, urns: List<String>): List<String> =
        nativeDeriveAddresses(walletId, urns.toTypedArray()).toList()

    /** Derive the compressed public key (lowercase hex) for [urn] - pubkey_scope material only. */
    fun derivePubkey(walletId: String, urn: String): String = nativeDerivePubkey(walletId, urn)

    private external fun nativeOpen(walletId: String, password: CharArray, frame: ByteArray): Int
    private external fun nativeClose(walletId: String)
    private external fun nativeCloseAll()
    private external fun nativeIsOpen(walletId: String): Boolean
    private external fun nativeDeriveAddresses(walletId: String, urns: Array<String>): Array<String>
    private external fun nativeDerivePubkey(walletId: String, urn: String): String
}
