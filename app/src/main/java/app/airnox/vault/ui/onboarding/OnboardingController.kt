package app.airnox.vault.ui.onboarding

import app.airnox.vault.R
import app.airnox.vault.crypto.EntropyUnavailableException
import app.airnox.vault.crypto.SeedGenerator
import app.airnox.vault.diag.Log
import app.airnox.vault.text.UiMessage
import app.airnox.vault.wallet.WalletNameInput
import app.airnox.vault.wallet.WalletNames
import java.nio.CharBuffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What onboarding asks of its host. */
interface OnboardingSeams {
    /** A wallet is added to a device that has one: the flow starts at the wallet choice and ends with the name. */
    val addMode: Boolean
    val vault: SeedVault

    /** The commit's native, keystore and store steps. */
    val device: CommitDevice

    /** The names of the wallets the device already holds; none on a first run. */
    val heldNames: List<String>

    fun commitStarted()
    fun stored()
    fun finished()
    fun pairDesktop()
    fun commitEnded()

    /** Adding a wallet was left before a commit. */
    fun cancelAdd()
}

/** What the phrase step is doing. Generation is not instant and can be refused, so it has states. */
sealed interface PhraseState {
    data object Checking : PhraseState
    data object Generating : PhraseState
    data class Shown(val words: List<String>) : PhraseState
    data class Failed(val message: UiMessage) : PhraseState
}

/** What stands over the step: nothing, the commit running, or how it ended when it did not finish the flow. */
sealed interface CommitPhase {
    data object Idle : CommitPhase
    data object Sealing : CommitPhase

    /** Nothing was stored; [memory]: Argon2id could not get its memory. */
    data class Failed(val memory: Boolean) : CommitPhase
    data object WalletExists : CommitPhase
}

/** What onboarding shows: the [step], the [commit] over it, whether back [handlesBack] here, and the open step's
 * own facts; a fact of a step that is not open is at its default, so no word of a phrase outlives its step here. */
data class OnboardingState(
    val step: OnboardingStep,
    val commit: CommitPhase,
    val handlesBack: Boolean,
    /** The typed password's verdict; null while none is typed. */
    val password: PasswordVerdict? = null,
    val passwordMismatch: Boolean = false,
    val passwordAccepted: Boolean = false,
    val phrase: PhraseState = PhraseState.Checking,
    /** The 0-based positions the backup check asks for. */
    val confirmPositions: List<Int> = emptyList(),
    val confirmed: Boolean = false,
    val seedMode: SeedMode = SeedMode.BIP39,
    val importAccepted: Boolean = false,
    val imported: Boolean = false,
    val walletName: String = "",
    val nameTaken: Boolean = false,
    val nameAccepted: Boolean = false,
    val cold: Boolean = false,
) {
    /** Whether the screen shows or takes a secret, so the window must be FLAG_SECURE while it stands. */
    val showsSecret: Boolean
        get() = when (commit) {
            CommitPhase.Sealing -> true
            is CommitPhase.Failed, CommitPhase.WalletExists -> false
            CommitPhase.Idle -> when (step) {
                OnboardingStep.SetPassword, OnboardingStep.ShowRecoveryPhrase, OnboardingStep.ConfirmRecoveryPhrase,
                OnboardingStep.ImportMnemonic,
                -> true
                OnboardingStep.Welcome, OnboardingStep.EnableUnlock, OnboardingStep.CreateOrImport,
                OnboardingStep.ChooseMnemonicLength, OnboardingStep.NameWallet, OnboardingStep.Done,
                -> false
            }
        }
}

/** The presenter of onboarding and of adding a wallet: the steps and their back stack, what each step accepts, the
 * phrase's probe and generation (on [background]), and the one commit. The wallet is committed once, by [nameDone]
 * in both modes; a first run then shows its last step, whose [pairDesktop] and [later] only land. */
class OnboardingController(
    private val seams: OnboardingSeams,
    private val scope: CoroutineScope,
    /** The default name of the wallet with this number ("Wallet N"). */
    private val defaultName: (Int) -> String,
    private val background: CoroutineDispatcher = Dispatchers.Default,
    private val drawPositions: (Int) -> List<Int> = { ConfirmPositions.draw(it) },
    private val log: (String) -> Unit = { Log.w(LOG_TAG, it) },
) {
    val draft = OnboardingDraft()

    private val heldNames = seams.heldNames
    private val backStack = ArrayDeque<OnboardingStep>()
    private var step: OnboardingStep = if (seams.addMode) OnboardingStep.CreateOrImport else OnboardingStep.Welcome
    private var phase: CommitPhase = CommitPhase.Idle

    // The wallet is stored: this flow commits nothing more.
    private var stored = false

    private var commit: Job? = null
    private var closed = false

    private var repeated = CharArray(0)
    private var phrase: PhraseState = PhraseState.Checking
    private var generation: Job? = null
    private var positions: List<Int> = emptyList()
    private var answers: MutableList<String> = mutableListOf()
    private var importAccepted = false

    private val mutable = MutableStateFlow(snapshot())

    val state: StateFlow<OnboardingState> = mutable.asStateFlow()
    val current: OnboardingState get() = state.value

    /** Whether a step lies behind this one. */
    val canGoBack: Boolean get() = backStack.isNotEmpty()

    /** Whether a wallet the device holds already has [name], compared as names are shown. */
    fun nameTaken(name: String): Boolean = WalletNames.isTaken(name, heldNames)

    /** The number in the name step's default: one past the wallets held, or the next after it whose name no held
     * wallet has, so the step never opens on a name it refuses. */
    fun defaultWalletNumber(): Int {
        var number = heldNames.size + 1
        while (nameTaken(defaultName(number))) number++
        return number
    }

    fun getStarted() = goTo(OnboardingStep.SetPassword)

    /** The password field holds [typed], an array of the controller's own from here on, wiped when it is replaced. */
    fun passwordEdited(typed: CharArray) {
        draft.passwordTyped(typed)
        publish()
    }

    /** The repeat field holds [typed], owned and wiped as the password's is. */
    fun repeatEdited(typed: CharArray) {
        repeatTyped(typed)
        publish()
    }

    /** The flow was left, finished or not: it commits nothing more, wipes the passwords typed and drops the phrase and
     * the passphrase. A commit on its way is cancelled and reads the draft until it has ended, so they go then: a seal
     * never sees half of them. The last call. */
    fun close() {
        closed = true
        dropStepInput()
        draft.passwordTyped(CharArray(0))
        publish()
        val running = commit
        running?.cancel()
        if (running == null) draft.wipeSecrets() else running.invokeOnCompletion { draft.wipeSecrets() }
    }

    private fun repeatTyped(typed: CharArray) {
        repeated.fill('\u0000')
        repeated = typed
    }

    fun passwordChosen() {
        if (passwordAccepted()) goTo(OnboardingStep.EnableUnlock)
    }

    /** The unlock notice was read: the security steps end here, for good. */
    fun unlockRead() = commitSecurity()

    /** Make a phrase here, from a fresh BIP-39 draft: an import's seed mode must never reach the generation. */
    fun createWallet() {
        draft.beginCreate()
        goTo(OnboardingStep.ChooseMnemonicLength)
    }

    fun importWallet() = goTo(OnboardingStep.ImportMnemonic)

    /** A phrase of another length is another phrase; a re-pick of the same one keeps what may be written down. */
    fun chooseLength(strength: SeedGenerator.Bip39Strength) {
        if (draft.strength != strength) {
            draft.strength = strength
            draft.mnemonic = emptyList()
        }
        goTo(OnboardingStep.ShowRecoveryPhrase)
    }

    /** Drops the phrase shown, or the failure, and probes and generates again; nothing while that runs. */
    fun regenerate() {
        if (phrase == PhraseState.Checking || phrase == PhraseState.Generating) return
        draft.mnemonic = emptyList()
        preparePhrase()
        publish()
    }

    fun phraseWritten() {
        if (phrase is PhraseState.Shown) goTo(OnboardingStep.ConfirmRecoveryPhrase)
    }

    /** The backup check's field [index] holds [word]. */
    fun wordEdited(index: Int, word: String) {
        if (index !in answers.indices) return
        answers[index] = word
        publish()
    }

    fun confirmPhrase() {
        if (wordsMatch()) goTo(OnboardingStep.NameWallet)
    }

    /** Switches the import to [mode], which starts with nothing entered: the screen empties its fields first. */
    fun chooseSeedMode(mode: SeedMode) {
        if (mode == draft.seedMode || mode !in seams.vault.supportedModes) return
        draft.seedMode = mode
        importEdited("")
    }

    /** The import field holds [text]. The core alone decides whether it is a phrase or a seed. */
    fun importEdited(text: String) {
        importAccepted = seams.vault.isValidImport(draft.seedMode, text)
        publish()
    }

    /** The passphrase field holds [passphrase]; unheard off the import step, whose field is emptied as it goes. */
    fun passphraseEdited(passphrase: String) {
        if (step == OnboardingStep.ImportMnemonic) draft.passphrase = passphrase
    }

    /** Takes [text] as the wallet's phrase, or as its raw seed: one hex token, carried as typed. */
    fun importPhrase(text: String) {
        if (!seams.vault.isValidImport(draft.seedMode, text)) return
        draft.phraseImported(
            if (draft.seedMode == SeedMode.RAW_HD_SEED) listOf(text.trim()) else MnemonicTokens.words(text),
        )
        goTo(OnboardingStep.NameWallet)
    }

    fun nameEdited(name: String) {
        draft.walletName = WalletNameInput.limitEdit(draft.walletName, name)
        publish()
    }

    fun coldEdited(cold: Boolean) {
        draft.cold = cold
        publish()
    }

    /** The name is the last thing asked: the wallet is committed with it. */
    fun nameDone() {
        if (step == OnboardingStep.NameWallet && nameAccepted()) startCommit()
    }

    /** The last step's two ways on; the wallet is stored before it shows. */
    fun pairDesktop() {
        if (step == OnboardingStep.Done) seams.pairDesktop()
    }

    fun later() {
        if (step == OnboardingStep.Done) seams.finished()
    }

    /** Commits again after a failure. */
    fun retry() {
        if (phase is CommitPhase.Failed) startCommit()
    }

    /** The wallet is held already: adding one ends, and a first run goes back to the wallet choice, through the
     * one-way door, or back would reach the name of a wallet that was not made. */
    fun walletExistsRead() {
        if (phase != CommitPhase.WalletExists) return
        phase = CommitPhase.Idle
        if (seams.addMode) {
            publish()
            seams.cancelAdd()
        } else {
            commitSecurity()
        }
    }

    /** Back, the arrow's and the system's: nothing while the seed is sealed, the name step again from a failure or
     * a held wallet, else the step before; with none (the last step has none), it cancels adding a wallet, and is
     * the host's on a first run. */
    fun back() {
        when (phase) {
            CommitPhase.Sealing -> return
            is CommitPhase.Failed, CommitPhase.WalletExists -> {
                phase = CommitPhase.Idle
                publish()
            }
            CommitPhase.Idle -> {
                val before = backStack.removeLastOrNull()
                if (before != null) enter(before) else if (seams.addMode) seams.cancelAdd()
            }
        }
    }

    private fun goTo(next: OnboardingStep) {
        backStack.addLast(step)
        enter(next)
    }

    /** Leaves the security steps for good. A ONE-WAY door: the password underlies the rest, and walking back to it
     * from the wallet steps would let a person edit the password a phrase was already made under, so the stack is
     * cleared. */
    private fun commitSecurity() {
        backStack.clear()
        enter(OnboardingStep.CreateOrImport)
    }

    // What the open step made or was given and the draft does not keep.
    private fun dropStepInput() {
        generation?.cancel()
        generation = null
        phrase = PhraseState.Checking
        repeatTyped(CharArray(0))
        positions = emptyList()
        answers = mutableListOf()
        importAccepted = false
    }

    // Opens [next] with nothing of the step before it.
    private fun enter(next: OnboardingStep) {
        dropStepInput()
        step = next
        when (next) {
            OnboardingStep.ShowRecoveryPhrase -> preparePhrase()
            OnboardingStep.ConfirmRecoveryPhrase -> {
                positions = drawPositions(draft.mnemonic.size)
                answers = MutableList(positions.size) { "" }
            }
            OnboardingStep.ImportMnemonic -> importAccepted = seams.vault.isValidImport(draft.seedMode, "")
            OnboardingStep.NameWallet ->
                if (draft.walletName.isBlank()) draft.walletName = defaultName(defaultWalletNumber())
            OnboardingStep.Welcome, OnboardingStep.SetPassword, OnboardingStep.EnableUnlock,
            OnboardingStep.CreateOrImport, OnboardingStep.ChooseMnemonicLength, OnboardingStep.Done,
            -> Unit
        }
        publish()
    }

    /** Shows the draft's phrase, which may be written down already, or proves the random source and then generates
     * one. Only [EntropyUnavailableException] is called an entropy fault; any other failure is named by its type. */
    private fun preparePhrase() {
        if (draft.mnemonic.isNotEmpty()) {
            phrase = PhraseState.Shown(draft.mnemonic)
            return
        }
        phrase = PhraseState.Checking
        generation = scope.launch {
            val healthy = try {
                withContext(background) { seams.vault.entropySelfTest() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (probeFailed: Exception) {
                // A probe that could not even run is not a healthy probe.
                log("entropy probe failed: ${probeFailed.javaClass.simpleName}")
                false
            }
            if (!healthy) {
                show(PhraseState.Failed(ENTROPY_REFUSED))
                return@launch
            }
            show(PhraseState.Generating)
            val ended = try {
                val words = withContext(background) { seams.vault.generateMnemonic(draft.seedMode, draft.strength) }
                draft.mnemonic = words
                PhraseState.Shown(words)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (refused: EntropyUnavailableException) {
                PhraseState.Failed(ENTROPY_REFUSED)
            } catch (failed: Exception) {
                PhraseState.Failed(UiMessage.of(R.string.onboarding_generate_failed, failed.javaClass.simpleName))
            }
            show(ended)
        }
    }

    private fun show(now: PhraseState) {
        phrase = now
        publish()
    }

    /** The one place a wallet enters the registry ([commitWallet]), once: nothing while it runs or after it
     * stored. A cancellation (the view went: a relock, a screen lock removed) throws past the outcome, so a flow
     * that is gone shows no failure and does not finish. */
    private fun startCommit() {
        if (stored || closed || phase == CommitPhase.Sealing || !scope.isActive) return
        phase = CommitPhase.Sealing
        publish()
        seams.commitStarted()
        commit = scope.launch {
            try {
                when (val outcome = commitWallet(draft, seams.device, log)) {
                    CommitOutcome.Committed -> {
                        stored = true
                        if (seams.addMode) seams.finished() else showReady()
                    }
                    CommitOutcome.Duplicate -> phase = CommitPhase.WalletExists
                    CommitOutcome.Dismissed -> phase = CommitPhase.Idle
                    is CommitOutcome.Failed -> phase = CommitPhase.Failed(outcome.memory)
                }
                publish()
            } finally {
                if (!stored) seams.commitEnded()
            }
        }
    }

    // "Wallet ready", for a wallet that is stored: there is no way back into the steps behind it.
    private fun showReady() {
        seams.stored()
        phase = CommitPhase.Idle
        backStack.clear()
        enter(OnboardingStep.Done)
    }

    private fun passwordAccepted() =
        PasswordPolicy.canContinue(CharBuffer.wrap(draft.password), CharBuffer.wrap(repeated))

    private fun wordsMatch() = positions.isNotEmpty() && positions.withIndex().all { (i, position) ->
        answers[i].trim().equals(draft.mnemonic.getOrNull(position), ignoreCase = true)
    }

    // A name that shows nothing once cleaned is blank.
    private fun nameAccepted() = WalletNames.clean(draft.walletName).isNotEmpty() && !nameTaken(draft.walletName)

    private fun publish() {
        mutable.value = snapshot()
    }

    private fun snapshot(): OnboardingState {
        val bare = OnboardingState(
            step = step,
            commit = phase,
            handlesBack = phase != CommitPhase.Idle || canGoBack || seams.addMode,
            seedMode = draft.seedMode,
            imported = draft.imported,
            walletName = draft.walletName,
            cold = draft.cold,
        )
        return when (step) {
            OnboardingStep.SetPassword -> bare.copy(
                password = draft.password.takeIf { it.isNotEmpty() }?.let { PasswordPolicy.evaluate(CharBuffer.wrap(it)) },
                passwordMismatch = repeated.isNotEmpty() && !repeated.contentEquals(draft.password),
                passwordAccepted = passwordAccepted(),
            )
            OnboardingStep.ShowRecoveryPhrase -> bare.copy(phrase = phrase)
            OnboardingStep.ConfirmRecoveryPhrase -> bare.copy(confirmPositions = positions, confirmed = wordsMatch())
            OnboardingStep.ImportMnemonic -> bare.copy(importAccepted = importAccepted)
            OnboardingStep.NameWallet ->
                bare.copy(nameTaken = nameTaken(draft.walletName), nameAccepted = nameAccepted())
            OnboardingStep.Welcome, OnboardingStep.EnableUnlock, OnboardingStep.CreateOrImport,
            OnboardingStep.ChooseMnemonicLength, OnboardingStep.Done,
            -> bare
        }
    }

    private companion object {
        const val LOG_TAG = "SwksVault"

        /** The device's random source refused, by a failed probe or a generation that threw after one that passed. */
        val ENTROPY_REFUSED: UiMessage = UiMessage.of(R.string.onboarding_entropy_refused)
    }
}
