package app.airnox.vault.ui.onboarding

import androidx.biometric.BiometricPrompt
import app.airnox.vault.R
import app.airnox.vault.crypto.Bip39Wordlist
import app.airnox.vault.crypto.EntropyUnavailableException
import app.airnox.vault.crypto.SeedGenerator
import app.airnox.vault.text.UiMessage
import app.airnox.vault.wallet.BiometricAuthException
import app.airnox.vault.wallet.VaultSession
import java.util.Collections
import java.util.concurrent.Executors
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The onboarding presenter: the one-way door after the security steps, the phrase that is never silently created
 * twice, and the one commit with its endings. */
class OnboardingControllerTest {

    /** Answers at once, with another phrase every time, so a kept phrase and a new one can be told apart. */
    private class FakeVault : SeedVault {
        var healthy = true
        var probes = 0
        var generations = 0
        var asked: SeedGenerator.Bip39Strength? = null
        var failure: RuntimeException? = null
        override val supportedModes = setOf(SeedMode.BIP39, SeedMode.RAW_HD_SEED)
        override fun wordlist() = Bip39Wordlist(listOf("abandon", "ability", "zoo"))
        override fun entropySelfTest(): Boolean {
            probes++
            return healthy
        }

        override fun generateMnemonic(mode: SeedMode, strength: SeedGenerator.Bip39Strength): List<String> {
            generations++
            asked = strength
            failure?.let { throw it }
            return List(strength.words) { "gen${generations}word${it + 1}" }
        }

        override fun isValidImport(mode: SeedMode, input: String) = input.isNotBlank()
    }

    /** Stores in memory; [faults] fail the seals, one each, in order, and [open] runs as the session's open. */
    private class FakeDevice : CommitDevice {
        var held = false
        val faults = ArrayDeque<Exception>()
        var seals = 0
        var stores = 0
        var open: suspend () -> Unit = {}
        var sealing: suspend () -> Unit = {}

        /** The phrase and the passphrase the draft held when the last seal read them, after [sealing]. */
        var sealedFrom: Pair<List<String>, String>? = null

        override suspend fun walletId(draft: OnboardingDraft) = "wi:test"
        override fun holds(walletId: String) = held
        override suspend fun seal(password: CharArray, draft: OnboardingDraft): ByteArray {
            seals++
            sealing()
            sealedFrom = draft.mnemonic to draft.passphrase
            faults.removeFirstOrNull()?.let { throw it }
            return ByteArray(32) { 7 }
        }

        override suspend fun store(walletId: String, draft: OnboardingDraft, frame: ByteArray) {
            stores++
        }

        override suspend fun openSession(walletId: String, password: CharArray, frame: ByteArray) = open()
    }

    /** Records what the flow says to its host, in order. */
    private inner class Seams(
        override val addMode: Boolean = false,
        override val heldNames: List<String> = emptyList(),
    ) : OnboardingSeams {
        val said: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val threads: MutableSet<Thread> = Collections.synchronizedSet(mutableSetOf())
        override val vault: SeedVault get() = this@OnboardingControllerTest.vault
        override val device: CommitDevice get() = this@OnboardingControllerTest.device
        private fun say(word: String) {
            said += word
            threads += Thread.currentThread()
        }

        override fun commitStarted() = say("started")
        override fun stored() = say("stored")
        override fun finished() = say("finished")
        override fun pairDesktop() = say("pair")
        override fun commitEnded() = say("ended")
        override fun cancelAdd() = say("cancelled")
    }

    /** A background that runs nothing until the test asks. */
    private class HeldBackground : CoroutineDispatcher() {
        private val tasks = ArrayDeque<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            tasks.addLast(block)
        }

        fun runNext() = tasks.removeFirst().run()
    }

    private val vault = FakeVault()
    private val device = FakeDevice()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val logged = mutableListOf<String>()

    @After
    fun tearDown() {
        scope.cancel()
        VaultSession.close()
    }

    private fun controller(
        seams: Seams = Seams(),
        scope: CoroutineScope = this.scope,
        background: CoroutineDispatcher = Dispatchers.Unconfined,
    ) = OnboardingController(
        seams, scope, defaultName = { "Wallet $it" }, background = background,
        drawPositions = { size -> listOf(0, size / 2, size - 1) }, log = { logged += it },
    )

    private val OnboardingController.step: OnboardingStep get() = current.step

    private fun OnboardingController.toWalletChoice() {
        getStarted()
        passwordEdited(PASSWORD.toCharArray())
        repeatEdited(PASSWORD.toCharArray())
        passwordChosen()
        unlockRead()
    }

    private fun OnboardingController.toPhrase(strength: SeedGenerator.Bip39Strength = SeedGenerator.Bip39Strength.WORDS_12) {
        toWalletChoice()
        createWallet()
        chooseLength(strength)
    }

    private fun OnboardingController.toName() {
        toWalletChoice()
        importWallet()
        importPhrase(PHRASE)
    }

    private fun OnboardingController.words(): List<String>? = (current.phrase as? PhraseState.Shown)?.words

    @Test
    fun `the security steps cannot be walked back into`() {
        val controller = controller()
        controller.getStarted()
        controller.passwordEdited(PASSWORD.toCharArray())
        controller.repeatEdited(PASSWORD.toCharArray())
        controller.passwordChosen()
        assertEquals(OnboardingStep.EnableUnlock, controller.step)
        assertTrue("before the door, back is available", controller.canGoBack)

        controller.unlockRead()

        assertEquals(OnboardingStep.CreateOrImport, controller.step)
        assertFalse("the door closed behind it", controller.canGoBack)
        assertFalse("system back is the host's", controller.current.handlesBack)
        controller.back()
        assertEquals("back() must be inert, not a silent step backwards", OnboardingStep.CreateOrImport, controller.step)
    }

    @Test
    fun `no amount of back reaches the password again`() {
        val controller = controller()
        controller.toPhrase()
        controller.phraseWritten()
        assertEquals(OnboardingStep.ConfirmRecoveryPhrase, controller.step)
        repeat(10) { controller.back() }
        assertEquals(OnboardingStep.CreateOrImport, controller.step)
    }

    @Test
    fun `the wallet steps behind the door are still a normal back stack`() {
        val controller = controller()
        controller.toPhrase()
        controller.phraseWritten()

        controller.back()
        assertEquals(OnboardingStep.ShowRecoveryPhrase, controller.step)
        controller.back()
        assertEquals(OnboardingStep.ChooseMnemonicLength, controller.step)
        controller.back()
        assertEquals(OnboardingStep.CreateOrImport, controller.step)
        assertFalse(controller.canGoBack)
    }

    @Test
    fun `add mode starts at the wallet choice with nothing behind it`() {
        // No security step to walk back into, because there never was one in this flow: back cancels the add instead.
        val seams = Seams(addMode = true)
        val controller = controller(seams)
        assertFalse(controller.canGoBack)
        assertEquals(OnboardingStep.CreateOrImport, controller.step)
        assertTrue(controller.current.handlesBack)
        controller.back()
        assertEquals(listOf("cancelled"), seams.said)
    }

    @Test
    fun `the length chooser sits between the wallet choice and the phrase`() {
        val controller = controller()
        controller.toPhrase()

        // Back from the phrase returns to the chooser, not past it: the length is the edit the phrase depends on.
        controller.back()
        assertEquals(OnboardingStep.ChooseMnemonicLength, controller.step)
        controller.back()
        assertEquals(OnboardingStep.CreateOrImport, controller.step)
    }

    // The name step's default counts the wallets the store already holds, and goes past a number whose name another
    // wallet has, or the step would open on a name it refuses.
    @Test
    fun `the default wallet number follows the wallets held and skips a name taken`() {
        assertEquals(1, controller().defaultWalletNumber())
        assertEquals(3, controller(Seams(addMode = true, heldNames = listOf("Main", "Cold"))).defaultWalletNumber())
        val taken = controller(Seams(addMode = true, heldNames = listOf("wallet 3", " Wallet 4")))
        assertEquals(5, taken.defaultWalletNumber())
        taken.importWallet()
        taken.importPhrase(PHRASE)
        assertEquals("Wallet 5", taken.current.walletName)
        assertTrue("the step opens on a name it takes", taken.current.nameAccepted)
    }

    @Test
    fun `a name another wallet holds is taken, however it is spaced or cased`() {
        val controller = controller(Seams(addMode = true, heldNames = listOf("Main")))
        assertTrue(controller.nameTaken(" mAIN "))
        assertFalse(controller.nameTaken("Main 2"))
        assertFalse(controller().nameTaken("Main"))
    }

    @Test
    fun `a name is kept as typed, held to its limit, and a blank one stays blank`() {
        val controller = controller()
        controller.toWalletChoice()
        controller.importWallet()
        controller.importPhrase(PHRASE)
        controller.nameEdited("")
        assertFalse(controller.current.nameAccepted)
        controller.nameDone()
        assertEquals("a blank name goes nowhere", OnboardingStep.NameWallet, controller.step)
        assertEquals("", controller.current.walletName)
        controller.nameEdited("a".repeat(30))
        assertEquals("a".repeat(24), controller.current.walletName)
        controller.back()
        controller.importPhrase(PHRASE)
        assertEquals("a name already there is not replaced", "a".repeat(24), controller.current.walletName)
    }

    @Test
    fun `the password step moves on only with a password the policy takes, and the repeat starts over on a return`() {
        val controller = controller()
        controller.getStarted()
        assertNull("nothing typed, nothing judged", controller.current.password)
        controller.passwordEdited(PASSWORD.toCharArray())
        controller.passwordChosen()
        assertEquals(OnboardingStep.SetPassword, controller.step)
        controller.repeatEdited("AirNox-test-8".toCharArray())
        assertTrue(controller.current.passwordMismatch)
        controller.repeatEdited(PASSWORD.toCharArray())
        controller.passwordChosen()
        assertEquals(OnboardingStep.EnableUnlock, controller.step)
        controller.back()
        assertEquals(PASSWORD, controller.draft.password.concatToString())
        assertFalse("the repeat is asked again", controller.current.passwordAccepted)
        assertFalse(controller.current.passwordMismatch)
    }

    @Test
    fun `the repeat is wiped when the step is left, and both passwords when the screen goes`() {
        val controller = controller()
        val typed = PASSWORD.toCharArray()
        val repeat = PASSWORD.toCharArray()
        controller.getStarted()
        controller.passwordEdited(typed)
        controller.repeatEdited(repeat)
        controller.passwordChosen()
        assertTrue("the repeat went with its step", repeat.all { it == '\u0000' })
        assertEquals("the password waits for the commit", PASSWORD, typed.concatToString())
        controller.back()
        val again = PASSWORD.toCharArray()
        controller.repeatEdited(again)
        controller.close()
        assertTrue(typed.all { it == '\u0000' })
        assertTrue(again.all { it == '\u0000' })
        assertEquals(0, controller.draft.password.size)
    }

    // ── The phrase ────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `aRepickOfTheSameLengthKeepsThePhrase and coming back keeps it, another length drops it`() {
        val controller = controller()
        controller.toPhrase()
        val written = controller.words()
        controller.phraseWritten()
        controller.back()
        assertEquals("coming back keeps it", written, controller.words())
        controller.back()
        controller.chooseLength(SeedGenerator.Bip39Strength.WORDS_12)
        assertEquals("the same length keeps it", written, controller.words())
        assertEquals("generated exactly once", 1, vault.generations)
        controller.back()
        controller.chooseLength(SeedGenerator.Bip39Strength.WORDS_24)
        assertEquals(24, controller.words()?.size)
        assertEquals(2, vault.generations)
    }

    @Test
    fun aFailedSelfTestRefusesAndNeverAsksForAPhrase() {
        vault.healthy = false
        val controller = controller()
        controller.toPhrase()
        assertEquals(PhraseState.Failed(UiMessage.of(R.string.onboarding_entropy_refused)), controller.current.phrase)
        assertEquals("a refused probe must not be followed by a generation", 0, vault.generations)
        controller.phraseWritten()
        assertEquals("there is nothing to have written down", OnboardingStep.ShowRecoveryPhrase, controller.step)
        vault.healthy = true
        controller.regenerate()
        assertEquals(12, controller.words()?.size)
    }

    @Test
    fun aRefusedGenerationIsReportedAsAnEntropyFault() {
        // The probe passes and generation refuses anyway: the screen cannot treat its own probe as a guarantee.
        vault.failure = EntropyUnavailableException("bip39: RNG self-test failed")
        val controller = controller()
        controller.toPhrase()
        assertEquals(PhraseState.Failed(UiMessage.of(R.string.onboarding_entropy_refused)), controller.current.phrase)
        assertTrue(controller.draft.mnemonic.isEmpty())
    }

    @Test
    fun anyOtherFailureIsNotCalledAnEntropyFault() {
        // What the JNI throws for everything that is not the entropy fault: the message names the type instead.
        vault.failure = RuntimeException("std::bad_alloc")
        val controller = controller()
        controller.toPhrase()
        assertEquals(
            PhraseState.Failed(UiMessage.of(R.string.onboarding_generate_failed, "RuntimeException")),
            controller.current.phrase,
        )
    }

    @Test
    fun regenerateProbesAndGeneratesAgain() {
        val controller = controller()
        controller.toPhrase()
        assertEquals("gen1word1", controller.words()?.first())
        controller.regenerate()
        assertEquals("gen2word1", controller.words()?.first())
        assertEquals("re-generating must re-run the health check too", 2, vault.probes)
        assertEquals(2, vault.generations)
        assertEquals(controller.words(), controller.draft.mnemonic)
    }

    @Test
    fun aPhraseAlreadyInTheDraftIsNotReplaced() {
        val controller = controller()
        controller.toWalletChoice()
        controller.createWallet()
        controller.draft.mnemonic = listOf("kept", "words")
        controller.chooseLength(SeedGenerator.Bip39Strength.WORDS_12)
        assertEquals(listOf("kept", "words"), controller.words())
        assertEquals("no generation on re-entry", 0, vault.generations)
        assertEquals("and no probe either", 0, vault.probes)
    }

    @Test
    fun theChosenLengthIsWhatGetsGenerated() {
        val controller = controller()
        controller.toPhrase(SeedGenerator.Bip39Strength.WORDS_24)
        assertEquals(SeedGenerator.Bip39Strength.WORDS_24, vault.asked)
        assertEquals(24, controller.draft.mnemonic.size)
    }

    @Test
    fun `the probe comes before the generation, and leaving the step while one runs drops its phrase`() {
        val background = HeldBackground()
        val controller = controller(background = background)
        controller.toPhrase()
        assertEquals(PhraseState.Checking, controller.current.phrase)
        assertEquals(0, vault.generations)
        background.runNext()
        assertEquals(PhraseState.Generating, controller.current.phrase)
        controller.regenerate()
        controller.phraseWritten()
        assertEquals("neither button works while it runs", OnboardingStep.ShowRecoveryPhrase, controller.step)
        controller.back()
        background.runNext()
        assertTrue("a phrase nobody saw is not kept", controller.draft.mnemonic.isEmpty())
    }

    /** The step is open again when the job it left behind ends, so a failure that job reported would show on it. */
    @Test
    fun `a probe or a generation left behind is no failure of the visit after it`() {
        for (ranBeforeLeaving in 0..1) {
            val background = HeldBackground()
            val controller = controller(background = background)
            controller.toPhrase()
            repeat(ranBeforeLeaving) { background.runNext() }
            controller.back()
            controller.chooseLength(SeedGenerator.Bip39Strength.WORDS_12)
            background.runNext()
            assertEquals("left after $ranBeforeLeaving", PhraseState.Checking, controller.current.phrase)
            assertEquals(emptyList<String>(), logged)
            repeat(2) { background.runNext() }
            assertEquals("the visit's own phrase", 12, controller.words()?.size)
        }
    }

    @Test
    fun `the backup check takes the words asked, in any case, and asks again on every visit`() {
        val controller = controller()
        controller.toPhrase()
        controller.phraseWritten()
        assertEquals("no word of the phrase stays in the state", PhraseState.Checking, controller.current.phrase)
        assertEquals(listOf(0, 6, 11), controller.current.confirmPositions)
        controller.wordEdited(0, " GEN1word1 ")
        controller.wordEdited(1, "gen1word7")
        controller.confirmPhrase()
        assertEquals("two of three go nowhere", OnboardingStep.ConfirmRecoveryPhrase, controller.step)
        controller.wordEdited(2, "gen1word12")
        assertTrue(controller.current.confirmed)
        controller.confirmPhrase()
        assertEquals(OnboardingStep.NameWallet, controller.step)
        controller.back()
        assertFalse(controller.current.confirmed)
    }

    // ── The import ────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `a switch of the seed mode starts with nothing entered, and a mode not offered is not taken`() {
        val controller = controller()
        controller.toWalletChoice()
        controller.importWallet()
        controller.importEdited(PHRASE)
        assertTrue(controller.current.importAccepted)
        controller.chooseSeedMode(SeedMode.RAW_HD_SEED)
        assertEquals(SeedMode.RAW_HD_SEED, controller.current.seedMode)
        assertFalse("the phrase typed is not the seed", controller.current.importAccepted)
        controller.chooseSeedMode(SeedMode.TON_MNEMONIC)
        assertEquals(SeedMode.RAW_HD_SEED, controller.current.seedMode)
    }

    @Test
    fun `a raw seed is carried as its one token, a phrase as its words, and a new phrase forgets the import`() {
        val controller = controller()
        controller.toWalletChoice()
        controller.importWallet()
        controller.chooseSeedMode(SeedMode.RAW_HD_SEED)
        controller.importPhrase(" 00ff 00ff\n")
        assertEquals(listOf("00ff 00ff"), controller.draft.mnemonic)
        assertTrue(controller.current.imported)
        controller.back()
        controller.chooseSeedMode(SeedMode.BIP39)
        controller.importPhrase(" abandon  ability\nzoo ")
        assertEquals(listOf("abandon", "ability", "zoo"), controller.draft.mnemonic)
        controller.back()
        controller.passphraseEdited("salt")
        controller.back()
        controller.createWallet()
        assertFalse(controller.current.imported)
        assertTrue(controller.draft.mnemonic.isEmpty())
        assertEquals("", controller.draft.passphrase)
    }

    /** What the emptied fields of the import screen would say, were they heard, once their step is left either way. */
    @Test
    fun `a field emptied after its step was left takes nothing from the draft`() {
        val controller = controller()
        controller.toWalletChoice()
        controller.importWallet()
        controller.passphraseEdited(EXTRA)
        fun emptied() {
            controller.importEdited("")
            controller.passphraseEdited("")
        }
        controller.back()
        emptied()
        controller.importWallet()
        assertEquals("a person who steps back finds the passphrase", EXTRA, controller.draft.passphrase)
        controller.importPhrase(PHRASE)
        emptied()
        assertEquals(OnboardingStep.NameWallet, controller.step)
        controller.nameDone()
        assertEquals("sealed as typed", WORDS to EXTRA, device.sealedFrom)
        assertEquals(1, device.stores)
    }

    // ── Leaving the flow ──────────────────────────────────────────────────────────────────────────────────────

    private fun assertHoldsNoPhrase(controller: OnboardingController) {
        assertEquals(emptyList<String>(), controller.draft.mnemonic)
        assertEquals("", controller.draft.passphrase)
        assertEquals(0, controller.draft.password.size)
        assertNull("nor does the state", controller.words())
    }

    @Test
    fun `a flow left at the phrase, at its check or at the name holds no phrase and no passphrase`() {
        val made = controller()
        made.toPhrase()
        made.close()
        assertHoldsNoPhrase(made)

        val checked = controller()
        checked.toPhrase()
        val words = checked.words().orEmpty()
        checked.phraseWritten()
        checked.current.confirmPositions.forEachIndexed { i, position -> checked.wordEdited(i, words[position]) }
        assertTrue(checked.current.confirmed)
        checked.close()
        assertHoldsNoPhrase(checked)
        assertFalse("the words typed went too", checked.current.confirmed)

        val imported = controller()
        imported.toWalletChoice()
        imported.importWallet()
        imported.passphraseEdited(EXTRA)
        imported.importPhrase(PHRASE)
        imported.close()
        assertHoldsNoPhrase(imported)
    }

    @Test
    fun `a phrase still being generated when the flow is left reaches nothing`() {
        val background = HeldBackground()
        val controller = controller(background = background)
        controller.toPhrase()
        background.runNext()
        assertEquals(PhraseState.Generating, controller.current.phrase)
        controller.close()
        background.runNext()
        assertHoldsNoPhrase(controller)
    }

    /** The seal does not hear the cancellation, so it ends with a frame, or a fault, after the flow was left. */
    @Test
    fun `a flow left while it seals stores nothing, and the seal never reads a draft half emptied`() {
        for (viewGoesFirst in listOf(true, false)) for (fault in listOf(null, IllegalStateException("no keystore"))) {
            val seams = Seams()
            val view = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            val sealed = CompletableDeferred<Unit>()
            device.sealing = { withContext(NonCancellable) { sealed.await() } }
            device.sealedFrom = null
            fault?.let { device.faults += it }
            val controller = controller(seams, scope = view)
            controller.toWalletChoice()
            controller.importWallet()
            controller.passphraseEdited(EXTRA)
            controller.importPhrase(PHRASE)
            controller.nameDone()
            if (viewGoesFirst) view.cancel()
            controller.close()
            sealed.complete(Unit)
            val case = "view first: $viewGoesFirst, fault: $fault"
            assertEquals(case, WORDS to EXTRA, device.sealedFrom)
            assertEquals(case, 0, device.stores)
            assertEquals(case, listOf("started", "ended"), seams.said)
            assertFalse("$case: the password went nowhere", VaultSession.isOpen)
            assertHoldsNoPhrase(controller)
            view.cancel()
        }
    }

    @Test
    fun `a flow left after a failed seal holds no phrase, and commits nothing more`() {
        val seams = Seams()
        device.faults += IllegalStateException("the keystore is unavailable")
        val controller = controller(seams)
        controller.toName()
        controller.nameDone()
        assertEquals("kept for the retry", WORDS, controller.draft.mnemonic)
        controller.close()
        assertHoldsNoPhrase(controller)
        controller.retry()
        controller.back()
        controller.nameDone()
        assertEquals(1, device.seals)
        assertEquals(listOf("started", "ended"), seams.said)
    }

    // ── The commit ────────────────────────────────────────────────────────────────────────────────────────────

    /** The thread a single-thread dispatcher stands in for the main one on, and what the state was written from. */
    private fun writesOf(act: suspend (CoroutineDispatcher, MutableSet<Thread>) -> Unit) {
        Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { main ->
            val writers: MutableSet<Thread> = Collections.synchronizedSet(mutableSetOf())
            runBlocking {
                val mainThread = withContext(main) { Thread.currentThread() }
                act(main, writers)
                assertEquals("written from the main thread alone", setOf(mainThread), writers)
            }
        }
    }

    /** Walks [walk] on [main] and waits for [until]; an unconfined collector runs on whichever thread wrote. */
    private suspend fun watched(
        seams: Seams, main: CoroutineDispatcher, writers: MutableSet<Thread>,
        walk: OnboardingController.() -> Unit, until: (OnboardingState) -> Boolean,
    ): OnboardingController {
        val done = CompletableDeferred<Unit>()
        val view = CoroutineScope(SupervisorJob() + main)
        val controller = withContext(main) {
            controller(seams, view, Dispatchers.Default).also { made ->
                scope.launch {
                    made.state.collect {
                        writers += Thread.currentThread()
                        if (until(it)) done.complete(Unit)
                    }
                }
                made.walk()
            }
        }
        withTimeout(TIMEOUT_MS) { done.await() }
        withContext(main) { view.cancel() }
        return controller
    }

    @Test
    fun thePhraseReachesTheDraftOnTheMainThread() = writesOf { main, writers ->
        val controller = watched(Seams(), main, writers, { toPhrase() }) { it.phrase is PhraseState.Shown }
        assertEquals(12, controller.draft.mnemonic.size)
    }

    @Test
    fun theCommitWritesTheFlowsStateOnTheMainThread() = writesOf { main, writers ->
        val seams = Seams()
        device.sealing = { withContext(Dispatchers.Default) { } }
        device.faults += IllegalStateException("the keystore is unavailable")
        watched(seams, main, writers, { toName(); nameDone() }) { it.commit is CommitPhase.Failed }
        withContext(main) { }
        assertEquals(listOf("started", "ended"), seams.said)
        assertEquals("and speaks to its host from it", writers, seams.threads)
    }

    @Test
    fun aFlowLeftDuringThePostStoreOpenDoesNotFinish() {
        val seams = Seams()
        device.open = { awaitCancellation() }
        val controller = controller(seams)
        controller.toName()
        controller.nameDone()
        assertEquals(CommitPhase.Sealing, controller.current.commit)

        scope.cancel()

        assertEquals("it does not finish, and says once that it ended", listOf("started", "ended"), seams.said)
        assertEquals("stored once", 1, device.stores)
        assertEquals("no failure is shown", CommitPhase.Sealing, controller.current.commit)
        assertEquals("", controller.draft.password.concatToString())
        assertEquals(emptyList<String>(), controller.draft.mnemonic)
        assertEquals("nor logged", emptyList<String>(), logged)
    }

    @Test
    fun `the name stores a first run's wallet, and only then is it said to be ready`() {
        val seams = Seams()
        val sealed = CompletableDeferred<Unit>()
        device.sealing = { sealed.await() }
        val controller = controller(seams)
        controller.toName()
        controller.nameEdited("Main")
        controller.nameDone()
        assertEquals("nothing is ready while it seals", OnboardingStep.NameWallet, controller.step)
        assertEquals(CommitPhase.Sealing, controller.current.commit)
        assertEquals(0, device.stores)

        sealed.complete(Unit)

        assertEquals(OnboardingStep.Done, controller.step)
        assertEquals(CommitPhase.Idle, controller.current.commit)
        assertEquals("Main", controller.current.walletName)
        assertEquals(1, device.stores)
        assertEquals(listOf("started", "stored"), seams.said)
        assertEquals("the password went with the store", "", controller.draft.password.concatToString())
        assertEquals("and the phrase", emptyList<String>(), controller.draft.mnemonic)
    }

    @Test
    fun `the last step's buttons choose only where to land`() {
        for ((press, word) in listOf<Pair<OnboardingController.() -> Unit, String>>(
            OnboardingController::later to "finished", OnboardingController::pairDesktop to "pair",
        )) {
            val seams = Seams()
            val controller = controller(seams)
            controller.toName()
            controller.press()
            assertEquals("no landing before the last step", emptyList<String>(), seams.said)
            val stored = device.stores
            controller.nameDone()
            controller.press()
            assertEquals(listOf("started", "stored", word), seams.said)
            assertEquals("stored once", stored + 1, device.stores)
        }
    }

    @Test
    fun `nothing leads back from the last step`() {
        val controller = controller()
        controller.toName()
        controller.nameDone()
        assertFalse(controller.canGoBack)
        assertFalse("system back is the host's", controller.current.handlesBack)
        controller.back()
        assertEquals(OnboardingStep.Done, controller.step)
    }

    @Test
    fun `a failure keeps the name step, and the retry stores the wallet`() {
        val seams = Seams()
        device.faults += IllegalStateException("the keystore is unavailable")
        val controller = controller(seams)
        controller.toName()
        controller.nameDone()
        assertEquals("a failure ends without a store", listOf("started", "ended"), seams.said)
        assertEquals(CommitPhase.Failed(memory = false), controller.current.commit)
        assertEquals(OnboardingStep.NameWallet, controller.step)
        assertEquals("the draft is kept for the retry", PASSWORD, controller.draft.password.concatToString())

        controller.retry()
        assertEquals(listOf("started", "ended", "started", "stored"), seams.said)
        assertEquals(OnboardingStep.Done, controller.step)
        assertEquals(1, device.stores)
    }

    @Test
    fun `a dismissed prompt keeps the name step as it was, and Finish asks again`() {
        val seams = Seams()
        device.faults += BiometricAuthException(BiometricPrompt.ERROR_USER_CANCELED, "dismissed")
        val controller = controller(seams)
        controller.toName()
        controller.nameEdited("Main")
        controller.coldEdited(true)
        controller.nameDone()
        assertEquals(CommitPhase.Idle, controller.current.commit)
        assertEquals(OnboardingStep.NameWallet, controller.step)
        assertEquals("Main", controller.current.walletName)
        assertTrue(controller.current.cold)
        assertEquals(0, device.stores)

        controller.nameDone()
        assertEquals(listOf("started", "ended", "started", "stored"), seams.said)
        assertEquals(1, device.stores)
    }

    @Test
    fun `a commit runs once, and back does nothing while it seals`() {
        val seams = Seams()
        val sealed = CompletableDeferred<Unit>()
        device.sealing = { sealed.await() }
        val controller = controller(seams)
        controller.toName()
        controller.nameDone()
        controller.nameDone()
        assertTrue("back is taken, so the host does not leave", controller.current.handlesBack)
        controller.back()
        assertEquals(CommitPhase.Sealing, controller.current.commit)
        assertEquals(OnboardingStep.NameWallet, controller.step)
        sealed.complete(Unit)
        // Every press that could reach a commit, after the wallet is stored.
        controller.walletExistsRead()
        controller.back()
        controller.retry()
        controller.nameDone()
        assertEquals(listOf("started", "stored"), seams.said)
        assertEquals(1, device.seals)
        assertEquals(1, device.stores)
    }

    @Test
    fun `an added wallet is stored once, whatever is pressed before the host takes the screen`() {
        VaultSession.open("vault-password".toCharArray())
        val seams = Seams(addMode = true)
        val controller = controller(seams)
        controller.importWallet()
        controller.importPhrase(PHRASE)
        controller.nameDone()
        controller.back()
        controller.retry()
        controller.nameDone()
        controller.later()
        assertEquals(listOf("started", "finished"), seams.said)
        assertEquals("the sealing stays up", CommitPhase.Sealing, controller.current.commit)
        assertEquals(1, device.stores)
    }

    /** The host would hold its gate for a commit that never runs, and so never ends. */
    @Test
    fun `a commit asked for once the view went is not started`() {
        val seams = Seams()
        val view = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = controller(seams, scope = view)
        controller.toName()
        view.cancel()
        controller.nameDone()
        assertEquals(emptyList<String>(), seams.said)
        assertEquals(CommitPhase.Idle, controller.current.commit)
    }

    @Test
    fun `back from a failure returns to the name step, its button as before`() {
        device.faults += IllegalStateException("the keystore is unavailable")
        val controller = controller()
        controller.toName()
        controller.nameDone()
        controller.back()
        assertEquals(CommitPhase.Idle, controller.current.commit)
        assertEquals(OnboardingStep.NameWallet, controller.step)
        controller.nameDone()
        assertEquals(1, device.stores)
    }

    @Test
    fun `a wallet the device holds leads a first run through the one-way door`() {
        device.held = true
        val seams = Seams()
        val controller = controller(seams)
        controller.toName()
        controller.nameDone()
        assertEquals(CommitPhase.WalletExists, controller.current.commit)
        assertEquals(listOf("started", "ended"), seams.said)
        controller.walletExistsRead()
        assertEquals(OnboardingStep.CreateOrImport, controller.step)
        assertFalse("the name of a wallet that was not made is out of reach", controller.canGoBack)
        assertFalse(controller.current.handlesBack)
    }

    @Test
    fun `adding a wallet commits with its name, and a held one leaves the flow`() {
        VaultSession.open("vault-password".toCharArray())
        val seams = Seams(addMode = true, heldNames = listOf("Main"))
        val controller = controller(seams)
        controller.importWallet()
        controller.importPhrase(PHRASE)
        controller.nameEdited("main")
        controller.nameDone()
        assertTrue(controller.current.nameTaken)
        assertEquals("a name taken starts no commit", emptyList<String>(), seams.said)
        controller.nameEdited("Cold")
        device.held = true
        controller.nameDone()
        controller.walletExistsRead()
        assertEquals(listOf("started", "ended", "cancelled"), seams.said)
        device.held = false
        controller.nameDone()
        assertEquals(listOf("started", "ended", "cancelled", "started", "finished"), seams.said)
    }

    @Test
    fun `the screens that show or take a secret say so, and no other`() {
        val secret = setOf(
            OnboardingStep.SetPassword, OnboardingStep.ShowRecoveryPhrase, OnboardingStep.ConfirmRecoveryPhrase,
            OnboardingStep.ImportMnemonic,
        )
        val steps = secret + setOf(
            OnboardingStep.Welcome, OnboardingStep.EnableUnlock, OnboardingStep.CreateOrImport,
            OnboardingStep.ChooseMnemonicLength, OnboardingStep.NameWallet, OnboardingStep.Done,
        )
        for (step in steps) {
            fun over(commit: CommitPhase) = OnboardingState(step, commit, handlesBack = true).showsSecret
            assertEquals("$step", step in secret, over(CommitPhase.Idle))
            assertTrue(over(CommitPhase.Sealing))
            assertFalse(over(CommitPhase.Failed(memory = true)) || over(CommitPhase.WalletExists))
        }
    }

    private companion object {
        const val PASSWORD = "AirNox-test-9"
        const val PHRASE = "abandon ability zoo"
        val WORDS = listOf("abandon", "ability", "zoo")
        const val EXTRA = "extra words"
        const val TIMEOUT_MS = 10_000L
    }
}
