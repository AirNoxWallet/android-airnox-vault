package app.airnox.vault.ui.onboarding

import android.text.Editable
import android.text.InputFilter
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import app.airnox.vault.R
import app.airnox.vault.crypto.SeedGenerator
import app.airnox.vault.databinding.ScreenOnboardingChoiceBinding
import app.airnox.vault.databinding.ScreenOnboardingConfirmBinding
import app.airnox.vault.databinding.ScreenOnboardingDoneBinding
import app.airnox.vault.databinding.ScreenOnboardingExistsBinding
import app.airnox.vault.databinding.ScreenOnboardingImportBinding
import app.airnox.vault.databinding.ScreenOnboardingLengthBinding
import app.airnox.vault.databinding.ScreenOnboardingNameBinding
import app.airnox.vault.databinding.ScreenOnboardingPasswordBinding
import app.airnox.vault.databinding.ScreenOnboardingPhraseBinding
import app.airnox.vault.databinding.ScreenOnboardingSealFailedBinding
import app.airnox.vault.databinding.ScreenOnboardingSealingBinding
import app.airnox.vault.databinding.ScreenOnboardingUnlockBinding
import app.airnox.vault.databinding.ScreenOnboardingWelcomeBinding
import app.airnox.vault.ui.components.HelpTopic
import app.airnox.vault.ui.components.PasswordFieldView
import app.airnox.vault.ui.components.SecretEditText
import app.airnox.vault.ui.components.text
import app.airnox.vault.wallet.WalletNameInput
import java.nio.CharBuffer

/** One onboarding screen, bound: [root] is its view, not attached yet, [render] sets a state on it, and [gone] is
 * the last call, once it is taken away. */
internal interface OnboardingFrame {
    val root: View
    fun render(state: OnboardingState) = Unit
    fun gone() = Unit
}

/** Inflates the screen [state] names for [into], not attached, and wires it to [controller]: the commit's own
 * screen while one stands over the step, else the step's. */
internal fun onboardingFrame(
    state: OnboardingState,
    inflater: LayoutInflater,
    into: ViewGroup,
    controller: OnboardingController,
    seams: OnboardingSeams,
): OnboardingFrame = when (state.commit) {
    CommitPhase.Sealing -> StillFrame(ScreenOnboardingSealingBinding.inflate(inflater, into, false).root)
    is CommitPhase.Failed -> SealFailedFrame(ScreenOnboardingSealFailedBinding.inflate(inflater, into, false), controller)
    CommitPhase.WalletExists -> ScreenOnboardingExistsBinding.inflate(inflater, into, false).let { binding ->
        binding.ok.setOnClickListener { controller.walletExistsRead() }
        StillFrame(binding.root)
    }
    CommitPhase.Idle -> when (state.step) {
        OnboardingStep.Welcome -> ScreenOnboardingWelcomeBinding.inflate(inflater, into, false).let { binding ->
            binding.getStarted.setOnClickListener { controller.getStarted() }
            StillFrame(binding.root)
        }
        OnboardingStep.SetPassword ->
            PasswordFrame(ScreenOnboardingPasswordBinding.inflate(inflater, into, false), controller)
        OnboardingStep.EnableUnlock -> ScreenOnboardingUnlockBinding.inflate(inflater, into, false).let { binding ->
            binding.root.helpTopic = HelpTopic.DEVICE_UNLOCK
            binding.next.setOnClickListener { controller.unlockRead() }
            StillFrame(binding.root)
        }
        OnboardingStep.CreateOrImport ->
            choiceFrame(ScreenOnboardingChoiceBinding.inflate(inflater, into, false), controller, seams.addMode)
        OnboardingStep.ChooseMnemonicLength ->
            lengthFrame(ScreenOnboardingLengthBinding.inflate(inflater, into, false), controller)
        OnboardingStep.ShowRecoveryPhrase ->
            PhraseFrame(ScreenOnboardingPhraseBinding.inflate(inflater, into, false), controller)
        OnboardingStep.ConfirmRecoveryPhrase ->
            ConfirmFrame(ScreenOnboardingConfirmBinding.inflate(inflater, into, false), controller, seams.vault)
        OnboardingStep.ImportMnemonic ->
            ImportFrame(ScreenOnboardingImportBinding.inflate(inflater, into, false), controller, seams.vault)
        OnboardingStep.NameWallet -> NameFrame(ScreenOnboardingNameBinding.inflate(inflater, into, false), controller)
        OnboardingStep.Done -> DoneFrame(ScreenOnboardingDoneBinding.inflate(inflater, into, false), controller)
    }
}

/** A screen no state changes once it is up. */
private class StillFrame(override val root: View) : OnboardingFrame

// Adding a wallet can be cancelled and is not the first wallet; a first run has nothing behind this step.
private fun choiceFrame(
    binding: ScreenOnboardingChoiceBinding,
    controller: OnboardingController,
    addMode: Boolean,
): OnboardingFrame {
    binding.root.showBack = addMode
    if (addMode) binding.root.lead = ""
    binding.create.setOnClickListener { controller.createWallet() }
    binding.importWallet.setOnClickListener { controller.importWallet() }
    return StillFrame(binding.root)
}

private fun lengthFrame(binding: ScreenOnboardingLengthBinding, controller: OnboardingController): OnboardingFrame {
    val res = binding.root.resources
    SeedGenerator.Bip39Strength.entries.forEach { strength ->
        val row = when (strength) {
            SeedGenerator.Bip39Strength.WORDS_12 -> binding.length12
            SeedGenerator.Bip39Strength.WORDS_15 -> binding.length15
            SeedGenerator.Bip39Strength.WORDS_18 -> binding.length18
            SeedGenerator.Bip39Strength.WORDS_21 -> binding.length21
            SeedGenerator.Bip39Strength.WORDS_24 -> binding.length24
        }
        row.title = res.getQuantityString(R.plurals.onboarding_length_words, strength.words, strength.words)
        row.subtitle = res.getString(R.string.onboarding_length_entropy, strength.entropyBits)
        row.setOnClickListener { controller.chooseLength(strength) }
    }
    return StillFrame(binding.root)
}

private fun TextView.onText(edited: (String) -> Unit): TextWatcher =
    doAfterTextChanged { edited(it?.toString().orEmpty()) }

/** The inputs of one screen that a phrase, a seed or a passphrase is typed into. [empty], for the screen that goes,
 * overwrites each input's buffer and empties it. Copies the keyboard or the layout made are out of its reach. */
private class SecretInputs {
    private val heard = mutableListOf<Pair<TextView, TextWatcher>>()

    fun hear(input: TextView, edited: (String) -> Unit) {
        heard += input to input.onText(edited)
    }

    // Unheard first, so that emptying an input takes nothing from the draft, which the next steps need. setText, not
    // clear(): it also forgets the undo history.
    fun empty() = heard.forEach { (input, watcher) ->
        input.removeTextChangedListener(watcher)
        input.editableText?.let { it.replace(0, it.length, CharBuffer.wrap(CharArray(it.length))) }
        input.setText("")
    }
}

/** Hands over what the field holds after each change, as an array of the receiver's own. */
private fun PasswordFieldView.onChars(edited: (CharArray) -> Unit): TextWatcher =
    input.doAfterTextChanged { edited(it.chars()) }

private fun Editable?.chars(): CharArray {
    if (this == null) return CharArray(0)
    return CharArray(length).also { getChars(0, length, it, 0) }
}

/** The app password and its repeat, which starts empty on every visit. Both leave as characters, never as a
 * String, and the fields' own buffers are overwritten when the screen goes. */
private class PasswordFrame(
    private val binding: ScreenOnboardingPasswordBinding,
    controller: OnboardingController,
) : OnboardingFrame {
    override val root: View get() = binding.root

    // A password below the recommendation is refused while strength is enforced, else allowed and advised against.
    private val below: TextView =
        if (PasswordPolicy.STRENGTH_IS_ENFORCED) binding.passwordRefused else binding.passwordAdvised

    private val watchers: List<Pair<PasswordFieldView, TextWatcher>>

    init {
        binding.root.helpTopic = HelpTopic.APP_PASSWORD
        binding.password.input.setText(CharBuffer.wrap(controller.draft.password))
        watchers = listOf(
            binding.password to binding.password.onChars(controller::passwordEdited),
            binding.passwordRepeat to binding.passwordRepeat.onChars(controller::repeatEdited),
        )
        binding.next.setOnClickListener { controller.passwordChosen() }
    }

    // Unheard, so that emptying the field does not empty the draft, whose password the next steps need.
    override fun gone() = watchers.forEach { (field, watcher) ->
        field.input.removeTextChangedListener(watcher)
        field.take().fill('\u0000')
    }

    override fun render(state: OnboardingState) {
        val verdict = state.password
        binding.meter.isVisible = verdict != null
        if (verdict != null && binding.meter.verdict != verdict) binding.meter.verdict = verdict
        val line = verdict?.let { PasswordPolicy.belowRecommendationLine(it) }
        below.isVisible = line != null
        if (line != null) below.setText(line)
        binding.mismatch.isVisible = state.passwordMismatch
        binding.next.isEnabled = state.passwordAccepted
    }
}

/** The phrase: what the phone is doing, why there is none, or the words and the way on. */
private class PhraseFrame(
    private val binding: ScreenOnboardingPhraseBinding,
    controller: OnboardingController,
) : OnboardingFrame {
    override val root: View get() = binding.root

    init {
        binding.written.setOnClickListener { controller.phraseWritten() }
        binding.regenerate.setOnClickListener { controller.regenerate() }
        binding.tryAgain.setOnClickListener { controller.regenerate() }
    }

    override fun render(state: OnboardingState) {
        val phrase = state.phrase
        val waiting = when (phrase) {
            PhraseState.Checking -> R.string.onboarding_checking_entropy
            PhraseState.Generating -> R.string.onboarding_generating
            is PhraseState.Shown, is PhraseState.Failed -> null
        }
        binding.progress.isVisible = waiting != null
        if (waiting != null) binding.progressWords.setText(waiting)

        val failure = (phrase as? PhraseState.Failed)?.message
        binding.failed.isVisible = failure != null
        if (failure != null) binding.failed.text = failure.text(root.resources)
        binding.tryAgain.isVisible = failure != null

        val words = (phrase as? PhraseState.Shown)?.words
        if (binding.words.words != words.orEmpty()) binding.words.words = words.orEmpty()
        listOf(binding.warning, binding.words, binding.written, binding.regenerate).forEach { it.isVisible = words != null }
    }
}

/** The backup check: a field for each word asked, named after its place, counted from 1, emptied as the screen goes. */
private class ConfirmFrame(
    private val binding: ScreenOnboardingConfirmBinding,
    controller: OnboardingController,
    vault: SeedVault,
) : OnboardingFrame {
    override val root: View get() = binding.root
    private val fields = listOf(binding.word1, binding.word2, binding.word3)
    private val inputs = SecretInputs()

    init {
        val res = root.resources
        val asked = controller.current.confirmPositions.map { it + 1 }
        val wordlist = vault.wordlist()
        fields.forEachIndexed { i, field ->
            field.isVisible = i < asked.size
            if (i >= asked.size) return@forEachIndexed
            field.label = res.getString(R.string.onboarding_word_n, asked[i])
            field.wordlist = wordlist
            inputs.hear(field.input) { controller.wordEdited(i, it) }
        }
        // A phrase too short to ask every word has no sentence naming them.
        if (asked.size == fields.size) {
            binding.root.lead = res.getString(R.string.onboarding_confirm_hint, asked[0], asked[1], asked[2])
        }
        binding.confirm.setOnClickListener { controller.confirmPhrase() }
    }

    override fun render(state: OnboardingState) {
        binding.confirm.isEnabled = state.confirmed
    }

    override fun gone() = inputs.empty()
}

/** The import: the modes the device offers, one selected, and that mode's field, which a switch of mode empties. Every
 * field is emptied as the screen goes; a return finds the passphrase put back, and the phrase to type again. */
private class ImportFrame(
    private val binding: ScreenOnboardingImportBinding,
    private val controller: OnboardingController,
    vault: SeedVault,
) : OnboardingFrame {
    override val root: View get() = binding.root
    private val modes: Map<SeedMode, SeedModeRowView> = SeedMode.entries.associateWith { rowOf(it) }
    private val inputs = SecretInputs()

    init {
        binding.seedModes.isVisible = vault.supportedModes.size > 1
        modes.forEach { (mode, row) ->
            row.isVisible = mode in vault.supportedModes
            row.setOnClickListener { choose(mode) }
        }
        binding.phrase.wordlist = vault.wordlist()
        inputs.hear(binding.phrase.input, controller::importEdited)
        inputs.hear(binding.hexSeed, controller::importEdited)
        binding.passphrase.input.setText(controller.draft.passphrase)
        inputs.hear(binding.passphrase.input, controller::passphraseEdited)
        binding.importPhrase.setOnClickListener {
            controller.importPhrase(fieldOf(controller.current.seedMode).text?.toString().orEmpty())
        }
    }

    private fun rowOf(mode: SeedMode): SeedModeRowView = when (mode) {
        SeedMode.BIP39 -> binding.modeBip39
        SeedMode.TON_MNEMONIC -> binding.modeTon
        SeedMode.RAW_HD_SEED -> binding.modeRaw
    }

    private fun fieldOf(mode: SeedMode): SecretEditText =
        if (mode == SeedMode.RAW_HD_SEED) binding.hexSeed else binding.phrase.input

    // setText, not clear(): it also forgets the field's undo history, which would bring the phrase back.
    private fun choose(mode: SeedMode) {
        if (mode == controller.current.seedMode) return
        binding.phrase.input.setText("")
        binding.hexSeed.setText("")
        controller.chooseSeedMode(mode)
    }

    override fun render(state: OnboardingState) {
        modes.forEach { (mode, row) -> row.isSelected = mode == state.seedMode }
        val raw = state.seedMode == SeedMode.RAW_HD_SEED
        binding.hexSeedBox.isVisible = raw
        binding.phrase.isVisible = !raw
        binding.passphrase.isVisible = !raw
        binding.importPhrase.isEnabled = state.importAccepted
    }

    override fun gone() = inputs.empty()
}

/** The wallet's name and whether it is cold. The field holds what a name may, as the rename question's does. */
private class NameFrame(
    private val binding: ScreenOnboardingNameBinding,
    controller: OnboardingController,
) : OnboardingFrame {
    override val root: View get() = binding.root

    init {
        binding.name.filters = arrayOf(InputFilter.LengthFilter(WalletNameInput.MAX_UNITS))
        binding.name.setText(controller.current.walletName)
        binding.name.onText(controller::nameEdited)
        binding.cold.isChecked = controller.current.cold
        binding.cold.setOnCheckedChangeListener { _, cold -> controller.coldEdited(cold) }
        binding.finish.setOnClickListener { controller.nameDone() }
    }

    override fun render(state: OnboardingState) {
        // The last step of either path: four after a phrase made here, two after one imported.
        val steps = if (state.imported) IMPORT_STEPS else CREATE_STEPS
        binding.root.setStep(steps, steps)
        val taken = if (state.nameTaken) root.resources.getString(R.string.wallet_name_taken) else null
        if (binding.nameField.error?.toString() != taken) binding.nameField.error = taken
        binding.finish.isEnabled = state.nameAccepted
    }

    private companion object {
        const val CREATE_STEPS = 4
        const val IMPORT_STEPS = 2
    }
}

/** The wallet that is ready, by its name and its kind. */
private class DoneFrame(
    private val binding: ScreenOnboardingDoneBinding,
    controller: OnboardingController,
) : OnboardingFrame {
    override val root: View get() = binding.root

    init {
        binding.pairDesktop.setOnClickListener { controller.pairDesktop() }
        binding.later.setOnClickListener { controller.later() }
    }

    override fun render(state: OnboardingState) {
        val res = root.resources
        binding.root.lead = res.getString(R.string.onboarding_done_sealed, state.walletName)
        binding.wallet.title = state.walletName
        binding.wallet.subtitle = res.getString(state.seedMode.displayName)
    }
}

/** Nothing was stored; a retry runs the commit again. */
private class SealFailedFrame(
    private val binding: ScreenOnboardingSealFailedBinding,
    controller: OnboardingController,
) : OnboardingFrame {
    override val root: View get() = binding.root

    init {
        binding.tryAgain.setOnClickListener { controller.retry() }
    }

    override fun render(state: OnboardingState) {
        val memory = (state.commit as? CommitPhase.Failed)?.memory == true
        binding.failedMemory.isVisible = memory
        binding.failedBody.isVisible = !memory
    }
}
