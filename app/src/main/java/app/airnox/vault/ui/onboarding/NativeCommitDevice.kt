package app.airnox.vault.ui.onboarding

import androidx.fragment.app.FragmentActivity
import app.airnox.vault.R
import app.airnox.vault.crypto.KdfCalibration
import app.airnox.vault.crypto.SeedKeystore
import app.airnox.vault.wallet.SwksHardwareEnvelope
import app.airnox.vault.wallet.WalletIdentity
import app.airnox.vault.wallet.WalletSession
import app.airnox.vault.wallet.WalletStore
import app.airnox.vault.wallet.authenticateUser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The real [CommitDevice]: the native derivation and the memory-hard seal on [Dispatchers.Default], the hardware
 * wrap inside a prompt [activity] hosts, the wallet stored in [WalletStore], and the native session opened. */
internal class NativeCommitDevice(private val activity: FragmentActivity) : CommitDevice {
    override suspend fun walletId(draft: OnboardingDraft): String = withContext(Dispatchers.Default) {
        when (draft.seedMode) {
            SeedMode.BIP39 -> WalletIdentity.bip39(draft.mnemonic, draft.passphrase)
            SeedMode.RAW_HD_SEED -> WalletIdentity.rawSeed(draft.mnemonic.firstOrNull().orEmpty())
            SeedMode.TON_MNEMONIC -> error("TON is not a supported seal mode")
        }
    }

    override fun holds(walletId: String): Boolean = WalletStore.wallets.any { it.id == walletId }

    override suspend fun seal(password: CharArray, draft: OnboardingDraft): ByteArray = withContext(Dispatchers.Default) {
        when (draft.seedMode) {
            SeedMode.BIP39 ->
                SeedKeystore.sealBip39(password, draft.mnemonic, draft.passphrase, KdfCalibration.forThisDevice())
            SeedMode.RAW_HD_SEED -> SeedKeystore.sealRawSeed(
                password, draft.mnemonic.firstOrNull().orEmpty(), KdfCalibration.forThisDevice(),
            )
            SeedMode.TON_MNEMONIC -> error("TON is not a supported seal mode")
        }
    }

    // Key generation off the main thread, the prompt on it, the wrap at once inside the key's window.
    override suspend fun store(walletId: String, draft: OnboardingDraft, frame: ByteArray) {
        withContext(Dispatchers.Default) { SwksHardwareEnvelope.prepareKey(WalletStore.holdsWindowedSeal()) }
        authenticateUser(
            activity,
            activity.getString(R.string.biometric_seal_title),
            activity.getString(R.string.biometric_seal_subtitle),
            activity.getString(R.string.biometric_cancel),
        )
        withContext(Dispatchers.Default) {
            WalletStore.add(
                walletId,
                draft.walletName,
                draft.seedMode.storedSpelling,
                SwksHardwareEnvelope.wrap(frame),
                imported = draft.imported,
                cold = draft.cold,
            )
        }
    }

    // A full Argon2id decrypt, about a second: off the main thread.
    override suspend fun openSession(walletId: String, password: CharArray, frame: ByteArray) {
        withContext(Dispatchers.Default) { WalletSession.open(walletId, password, frame) }
    }
}
