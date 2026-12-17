package app.airnox.vault.ui.onboarding

import androidx.annotation.StringRes
import app.airnox.vault.wallet.WalletNameInput
import app.airnox.vault.R
import app.airnox.vault.crypto.SeedGenerator

/** Seed formats the device supports. The SAP wi: check is seed-mode dispatched (bip39 vs ton). */
enum class SeedMode(
    @StringRes val displayName: Int,
    @StringRes val detail: Int,
    val storedSpelling: String,
) {
    BIP39(
        R.string.onboarding_seed_mode_bip39,
        R.string.onboarding_seed_mode_bip39_detail,
        storedSpelling = "BIP-39",
    ),
    TON_MNEMONIC(
        R.string.onboarding_seed_mode_ton,
        R.string.onboarding_seed_mode_ton_detail,
        storedSpelling = "TON mnemonic",
    ),
    RAW_HD_SEED(
        R.string.onboarding_seed_mode_raw,
        R.string.onboarding_seed_mode_raw_detail,
        storedSpelling = "Raw HD seed",
    ),
}

/** Linear onboarding steps. Create and import share the tail (name -> done). */
sealed interface OnboardingStep {
    data object Welcome : OnboardingStep
    data object SetPassword : OnboardingStep
    data object EnableUnlock : OnboardingStep
    data object CreateOrImport : OnboardingStep
    data object ChooseMnemonicLength : OnboardingStep
    data object ShowRecoveryPhrase : OnboardingStep
    data object ConfirmRecoveryPhrase : OnboardingStep
    data object ImportMnemonic : OnboardingStep
    data object NameWallet : OnboardingStep
    data object Done : OnboardingStep
}

/** In-progress onboarding data, the presenter's alone. The password is characters, wiped when replaced and by
 * [wipeSecrets]. The seed itself is sealed natively at the flow's end and never enters the JVM. */
class OnboardingDraft {
    /** The app password as typed, empty when a wallet is added to a device that has one. This draft's own array. */
    var password: CharArray = CharArray(0)
        private set

    var seedMode = SeedMode.BIP39

    /** How long a generated phrase should be. */
    var strength = SeedGenerator.Bip39Strength.WORDS_12
    var mnemonic: List<String> = emptyList()
    var passphrase = ""

    /** Whether the phrase was entered on the import step rather than made here: the journal tells the two apart. */
    var imported = false
        private set

    /** Whether the wallet is added cold: sealed at every app unlock, opened only by its own Unlock. Unticked first. */
    var cold = false

    /** The name the wallet is sealed under, and what the name step shows: held to [WalletNameInput.MAX_UNITS]
     * where it is kept, so the field never holds more (a paste past the limit keeps its first 24 units). */
    var walletName: String = ""
        set(value) {
            field = WalletNameInput.cut(value)
        }

    /** The import step accepted [phrase] as the wallet's phrase (a raw seed: its one token). */
    fun phraseImported(phrase: List<String>) {
        mnemonic = phrase
        imported = true
    }

    /** Takes [typed] as the password: the draft owns the array from here on, and the one held before is wiped. */
    fun passwordTyped(typed: CharArray) {
        if (typed !== password) password.fill('\u0000')
        password = typed
    }

    /** Wipe the password, drop the phrase and the passphrase: the wallet is sealed, and the draft holds none of them. */
    fun wipeSecrets() {
        passwordTyped(CharArray(0))
        mnemonic = emptyList()
        passphrase = ""
    }

    /** Prepares the draft for creating a wallet: always BIP-39 and a fresh phrase. It clears any seed mode, phrase
     * or passphrase left over from a visit to import. */
    fun beginCreate() {
        seedMode = SeedMode.BIP39
        strength = SeedGenerator.Bip39Strength.WORDS_12
        mnemonic = emptyList()
        passphrase = ""
        imported = false
    }
}
