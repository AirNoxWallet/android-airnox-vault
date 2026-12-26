package app.airnox.vault.ui.wallets

import app.airnox.vault.text.UiMessage
import app.airnox.vault.R
import app.airnox.vault.crypto.SapFingerprint
import app.airnox.vault.journal.ActionJournals
import app.airnox.vault.journal.JournalField
import app.airnox.vault.journal.JournalKind
import app.airnox.vault.journal.JournalOutcome
import app.airnox.vault.journal.RecordingJournalSink
import app.airnox.vault.transport.NativePeerStore
import app.airnox.vault.transport.SapPairingSession
import app.airnox.vault.wallet.WalletStore
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Who may see a wallet — the one thing on this screen that is read from the durable roster rather than from the
 * wallet store, and the one thing that can legitimately be unreadable. */
class WalletsControllerTest {

    private val walletA = "aaaaaaaaaaaaaaaa"
    private val walletB = "bbbbbbbbbbbbbbbb"

    private fun wallet(id: String, name: String) =
        ManagedWallet(id = id, name = name, fingerprint = id.take(8), seedMode = "12 words", canonEpoch = 0, bundleVersion = 0)

    private fun peer(name: String, tag: Byte, bound: Set<String>) = NativePeerStore.Peer(
        staticPub = ByteArray(32) { tag },
        name = name,
        boundWallets = bound,
        proAllowed = false,
        lastSeen = 1_700_000_000L,
        transport = SapPairingSession.Transport.QR,
        counter = null,
    )

    private class FakeDirectory(
        held: List<ManagedWallet>,
        val sharing: suspend () -> Map<String, List<SharedDesktop>>,
    ) : WalletDirectory {
        // Mutable, so a rename is observable as the list CHANGING rather than only as a call being made:
        // a directory that recorded the request and answered the old name would pass either way.
        val held = held.toMutableList()
        val changed = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
        override val changes: Flow<Unit> get() = changed
        val deleted = mutableListOf<String>()
        val renames = mutableListOf<Pair<String, String>>()
        override fun wallets(): List<ManagedWallet> = held
        var refusal: UiMessage? = null
        // Set: each delete waits on it, as a grant drop waits on the roster's lock.
        var hold: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        val inFlight = MutableStateFlow(emptySet<String>())
        override val deleting: StateFlow<Set<String>> get() = inFlight
        override suspend fun delete(id: String, name: String): UiMessage? {
            deleted += id
            inFlight.update { it + id }
            try {
                hold?.await()
                return refusal
            } finally {
                inFlight.update { it - id }
            }
        }
        val locks = mutableListOf<String>()
        val marks = mutableListOf<Pair<String, Boolean>>()
        override fun lock(id: String) {
            locks += id
        }
        override fun setCold(id: String, cold: Boolean): Boolean {
            marks += id to cold
            val i = held.indexOfFirst { it.id == id }
            if (i < 0) return false
            held[i] = held[i].copy(cold = cold, seedOpen = held[i].seedOpen && !cold)
            return true
        }
        override fun rename(id: String, name: String): Boolean {
            renames += id to name
            val i = held.indexOfFirst { it.id == id }
            if (i < 0) return false
            held[i] = held[i].copy(name = name)
            return true
        }

        override suspend fun sharing(): Map<String, List<SharedDesktop>> = sharing.invoke()
    }

    private fun desktop(name: String = "study desktop", id: String = "a".repeat(32)) = SharedDesktop(name, id)

    @Test
    fun `the device directory says which wallets' seeds are open`() {
        // A wallet held but not opened since the app started must not look like an open one.
        WalletStore.add(walletA, "Main", "12 words", ByteArray(0), imported = false)
        WalletStore.add(walletB, "Cold", "24 words", ByteArray(0), imported = false)
        try {
            val listed = DeviceWalletDirectory(seedOpen = { it == walletA }).wallets()
                .filter { it.id == walletA || it.id == walletB }
                .associate { it.id to it.seedOpen }
            assertEquals(mapOf(walletA to true, walletB to false), listed)
        } finally {
            WalletStore.remove(walletA)
            WalletStore.remove(walletB)
        }
    }

    @Test
    fun `the device directory locks a wallet, closes one marked cold, and leaves one marked hot shut`() {
        val closed = mutableListOf<String>()
        WalletStore.add(walletA, "Main", "12 words", ByteArray(0), imported = false)
        try {
            val directory = DeviceWalletDirectory(seedOpen = { true }, closeSeed = { closed += it })
            directory.lock(walletA)
            assertEquals(listOf(walletA), closed)
            assertTrue(directory.setCold(walletA, true))
            assertEquals(listOf(walletA, walletA), closed)
            assertTrue(directory.wallets().first { it.id == walletA }.cold)
            assertTrue(directory.setCold(walletA, false))
            assertEquals("marking hot opens nothing and closes nothing", listOf(walletA, walletA), closed)
            assertFalse(directory.wallets().first { it.id == walletA }.cold)
            assertFalse(directory.setCold("cccc9999cccc9999", true))
        } finally {
            WalletStore.remove(walletA)
        }
    }

    @Test
    fun `a rename or a mark the disk refuses is a refused change, the wallet as it was and its seed closed`() {
        val closed = mutableListOf<String>()
        WalletStore.attach(object : app.airnox.vault.wallet.WalletVault {
            override fun entries(): List<app.airnox.vault.wallet.VaultEntry> = emptyList()
            override fun add(id: String, name: String, seedModeLabel: String, sealedSeed: ByteArray, cold: Boolean) =
                app.airnox.vault.wallet.VaultEntry(id, name, seedModeLabel, cold)
            override fun setCold(id: String, cold: Boolean): app.airnox.vault.wallet.VaultEntry? =
                throw java.io.IOException("disk full")
            override fun rename(id: String, name: String): app.airnox.vault.wallet.VaultEntry? =
                throw java.io.IOException("disk full")
            override fun remove(id: String) = Unit
            override fun sealedSeed(id: String): ByteArray? = null
        })
        try {
            WalletStore.add(walletA, "Kept", "12 words", ByteArray(0), imported = false)
            val directory = DeviceWalletDirectory(seedOpen = { true }, closeSeed = { closed += it })
            assertFalse(directory.rename(walletA, "New"))
            assertFalse(directory.setCold(walletA, true))
            val held = directory.wallets().single { it.id == walletA }
            assertEquals("Kept", held.name)
            assertFalse(held.cold)
            assertEquals("the seed closes before the mark is tried", listOf(walletA), closed)
        } finally {
            WalletStore.remove(walletA)
            WalletStore.detachForTest()
        }
    }

    @Test
    fun `a card's mark writes one journal entry, and one refused while the wallet's Unlock runs writes none`() {
        val sink = RecordingJournalSink()
        try {
            WalletStore.journal = { sink }
            WalletStore.add(walletA, "Main", "12 words", ByteArray(0), imported = false)
            val gate = CompletableDeferred<Boolean>()
            val c = WalletsController(
                DeviceWalletDirectory(peers = { emptyList() }, seedOpen = { false }, opens = flowOf(0), closeSeed = {}),
                CoroutineScope(Dispatchers.Unconfined),
                unlocker = { gate.await() },
            )
            c.unlock(walletA)
            c.markCold(walletA, true)
            assertEquals(listOf(JournalOutcome.CREATED), sink.outcomes)
            gate.complete(true)
            c.markCold(walletA, true)
            c.markCold(walletA, false)
            val marks = sink.entries.drop(1).map { it.record }
            assertEquals(listOf(JournalOutcome.MARKED_COLD, JournalOutcome.MARKED_HOT), marks.map { it.outcome })
            assertTrue(marks.all { it.kind == JournalKind.WALLET_MARK && it.texts[JournalField.WALLET_ID] == walletA })
        } finally {
            WalletStore.journal = { null }
            WalletStore.remove(walletA)
            WalletStore.journal = { ActionJournals.journal }
        }
    }

    @Test
    fun `a card's Lock and its cold and hot marks reach the directory and show at once`() {
        val directory = FakeDirectory(listOf(wallet(walletA, "Main"), wallet(walletB, "Other"))) { emptyMap() }
        val c = WalletsController(directory, CoroutineScope(Dispatchers.Unconfined))
        c.lock(walletA)
        assertEquals(listOf(walletA), directory.locks)
        c.markCold(walletB, true)
        assertEquals(true, c.state.value.walletById(walletB)?.cold)
        c.markCold(walletB, false)
        assertEquals(listOf(walletB to true, walletB to false), directory.marks)
        assertEquals(false, c.state.value.walletById(walletB)?.cold)
    }

    @Test
    fun `a card's Unlock opens that wallet once, and waits while it does`() {
        val gate = CompletableDeferred<Boolean>()
        val asked = mutableListOf<String>()
        val c = WalletsController(
            FakeDirectory(listOf(wallet(walletA, "Main"), wallet(walletB, "Cold"))) { emptyMap() },
            CoroutineScope(Dispatchers.Unconfined),
            unlocker = { id -> asked += id; gate.await() },
        )
        assertTrue(c.canUnlock)

        c.unlock(walletB)
        assertEquals(walletB, c.state.value.unlockingId)
        c.unlock(walletA) // a second biometric while one is up is refused

        gate.complete(true)
        assertEquals(listOf(walletB), asked)
        assertNull(c.state.value.unlockingId)
    }

    @Test
    fun `a wallet being unlocked from its card cannot be marked until the open lands`() {
        val gate = CompletableDeferred<Boolean>()
        val directory = FakeDirectory(listOf(wallet(walletA, "Main"), wallet(walletB, "Other"))) { emptyMap() }
        val c = WalletsController(directory, CoroutineScope(Dispatchers.Unconfined), unlocker = { gate.await() })

        c.unlock(walletB)
        c.markCold(walletB, true)
        c.markCold(walletA, true) // another wallet's mark is not held up

        assertEquals(listOf(walletA to true), directory.marks)
        assertEquals(false, c.state.value.walletById(walletB)?.cold)
        gate.complete(true)
        c.markCold(walletB, true)
        assertEquals(listOf(walletA to true, walletB to true), directory.marks)
    }

    @Test
    fun `an Unlock that fails leaves the card offering it again`() {
        val c = WalletsController(
            FakeDirectory(listOf(wallet(walletA, "Main"))) { emptyMap() },
            CoroutineScope(Dispatchers.Unconfined),
            unlocker = { throw IllegalStateException("the keystore refused") },
        )

        c.unlock(walletA)

        assertNull(c.state.value.unlockingId)
    }

    @Test
    fun `with no unlocker a card cannot unlock here`() {
        val c = WalletsController(
            FakeDirectory(listOf(wallet(walletA, "Main"))) { emptyMap() },
            CoroutineScope(Dispatchers.Unconfined),
        )

        assertFalse(c.canUnlock)
        c.unlock(walletA)
        assertNull(c.state.value.unlockingId)
    }

    @Test
    fun `deleting a wallet takes it out of every desktop's grant before the wallet goes`() {
        // A wallet added back must be granted again: the grant names the seed-derived id, so it is dropped before the
        // wallet.
        val calls = mutableListOf<String>()
        val directory = DeviceWalletDirectory(
            peers = { emptyList() },
            dropGrants = { calls += "grants:$it" },
            forget = { calls += "forget:$it" },
        )
        kotlinx.coroutines.runBlocking { directory.delete("aaaa0000aaaa0000", "Main") }
        assertEquals(listOf("grants:aaaa0000aaaa0000", "forget:aaaa0000aaaa0000"), calls)
    }

    @Test
    fun `a roster that refuses the grant drop refuses the delete and removes nothing`() {
        val calls = mutableListOf<String>()
        val directory = DeviceWalletDirectory(
            peers = { emptyList() },
            dropGrants = { throw IllegalStateException("the roster is not bootstrapped (locked?)") },
            forget = { calls += "forget:$it" },
        )
        val said: Any? = kotlinx.coroutines.runBlocking { directory.delete("aaaa0000aaaa0000", "Main") }
        assertTrue("nothing is removed: $calls", calls.isEmpty())
        assertEquals(UiMessage.of(R.string.wallets_delete_refused_grants, "Main"), said)
    }

    @Test
    fun `a delete whose screen goes while the grant drop waits still removes the wallet`() {
        val calls = mutableListOf<String>()
        val roster = kotlinx.coroutines.CompletableDeferred<Unit>()
        val directory = DeviceWalletDirectory(
            peers = { emptyList() },
            dropGrants = { roster.await(); calls += "grants:$it" },
            forget = { calls += "forget:$it" },
        )
        kotlinx.coroutines.runBlocking {
            val deleting = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                runCatching { directory.delete("aaaa0000aaaa0000", "Main") }
            }
            deleting.cancel() // a tab switch, a lock or a recreation takes the view's scope
            roster.complete(Unit)
            deleting.join()
        }
        assertEquals(listOf("grants:aaaa0000aaaa0000", "forget:aaaa0000aaaa0000"), calls)
    }

    @Test
    fun `wallet files that cannot be removed are said, not thrown`() {
        val directory = DeviceWalletDirectory(
            peers = { emptyList() },
            dropGrants = {},
            forget = { throw java.io.IOException("wallet vault: could not remove wallet $it") },
        )
        val said: Any? = kotlinx.coroutines.runBlocking { directory.delete("aaaa0000aaaa0000", "Main") }
        assertEquals(UiMessage.of(R.string.wallets_delete_failed_files, "Main"), said)
    }

    @Test
    fun `a remove that fails another way is said too, not thrown into the screen's scope`() {
        val directory = DeviceWalletDirectory(
            peers = { emptyList() },
            dropGrants = {},
            forget = { throw SecurityException("the sweep was denied") },
        )
        val said: Any? = kotlinx.coroutines.runBlocking { directory.delete("aaaa0000aaaa0000", "Main") }
        assertEquals(UiMessage.of(R.string.wallets_delete_failed_files, "Main"), said)
    }

    /** Runs the controller's read eagerly, so a completed seam is observable without a scheduler. */
    private fun scope() = CoroutineScope(Dispatchers.Unconfined)

    @Test
    fun theLitTabTakesTheUserToTheTopOfTheSection() {
        // Tapping the already-lit tab on a wallet's detail leads back to the list.
        val controller = WalletsController(FakeDirectory(listOf(wallet(walletA, "Main"), wallet(walletB, "Second"))) { emptyMap() }, scope())
        controller.open(walletA)
        assertEquals(WalletsStep.Detail(walletA), controller.current)
        assertTrue(controller.canGoBack)

        controller.popToRoot()

        assertEquals(WalletsStep.List, controller.current)
        // The STACK goes too. A tab tap is "take me to the top", so leaving a trail would make the next
        // back press step straight into the screen the user just asked to leave.
        assertFalse("no trail behind a tab tap", controller.canGoBack)
    }

    @Test
    fun popToRootFromTheListIsHarmless() {
        val controller = WalletsController(FakeDirectory(listOf(wallet(walletA, "Main"))) { emptyMap() }, scope())

        controller.popToRoot()

        assertEquals(WalletsStep.List, controller.current)
        assertFalse(controller.canGoBack)
    }

    @Test
    fun theAclIsNotClaimedUntilItHasBeenRead() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val directory = FakeDirectory(listOf(wallet(walletA, "Main"))) {
            gate.await()
            mapOf(walletA to listOf(desktop()))
        }
        val controller = WalletsController(directory, scope())

        // Nothing has been read yet — and "nothing read" must not render as "shared with nobody".
        assertEquals(Sharing.Loading, controller.state.value.sharing)

        gate.complete(Unit)
        val loaded = controller.state.value.sharing as Sharing.Loaded
        assertEquals(listOf(desktop()), loaded.desktopsFor(walletA))
    }

    @Test
    fun aWalletNoDesktopHoldsIsAnAnswerRatherThanAnAbsence() = runBlocking {
        val directory = FakeDirectory(listOf(wallet(walletA, "Main"), wallet(walletB, "Cold"))) {
            mapOf(walletA to listOf(desktop()))
        }
        val controller = WalletsController(directory, scope())
        val loaded = controller.state.value.sharing as Sharing.Loaded
        assertEquals(listOf(desktop()), loaded.desktopsFor(walletA))
        assertEquals(emptyList<SharedDesktop>(), loaded.desktopsFor(walletB))
    }

    @Test
    fun anUnreadableRosterSaysSoRatherThanReportingEveryWalletPrivate() = runBlocking {
        val directory = FakeDirectory(listOf(wallet(walletA, "Main"))) {
            throw IllegalStateException("the device roster is locked")
        }
        val controller = WalletsController(directory, scope())
        val state = controller.state.value.sharing as Sharing.Unavailable
        // A diagnostic, so our words for what could not be read rather than its English log line.
        assertEquals(UiMessage.of(R.string.wallets_sharing_unreadable), state.reason)
    }

    @Test
    fun aScreenLeavingMidReadIsNotAFailureToPaint() = runBlocking {
        // A cancellation means nobody is waiting for the answer; turning it into "the roster could not be read" would
        // complain on the way out about an operation the user themselves ended.
        val gate = CompletableDeferred<Unit>()
        val scope = scope()
        val directory = FakeDirectory(listOf(wallet(walletA, "Main"))) {
            gate.await()
            throw CancellationException("the screen left")
        }
        val controller = WalletsController(directory, scope)
        // The first the controller starts; the others follow the directory's and the host's signals.
        val read = scope.coroutineContext.job.children.first()
        gate.complete(Unit)
        assertEquals(Sharing.Loading, controller.state.value.sharing)
        assertTrue(read.isCancelled)
    }

    @Test
    fun theLastWalletCannotBeDeleted() = runBlocking {
        val directory = FakeDirectory(listOf(wallet(walletA, "Main"))) { emptyMap() }
        val controller = WalletsController(directory, scope())
        controller.confirmDelete(walletA)
        assertEquals(emptyList<String>(), directory.deleted)
    }

    @Test
    fun deletingAWalletReachesTheStoreAndReturnsToTheList() = runBlocking {
        // The positive control: a confirmDelete that deleted nothing must not pass.
        val directory = FakeDirectory(listOf(wallet(walletA, "Main"), wallet(walletB, "Cold"))) { emptyMap() }
        val controller = WalletsController(directory, scope())
        controller.open(walletA)
        controller.askDelete(walletA)
        assertEquals(WalletDialog.Delete(walletA), controller.state.value.dialog)
        controller.confirmDelete(walletA)
        assertEquals(listOf(walletA), directory.deleted)
        assertEquals("the dialog does not outlive the wallet it asked about", null, controller.state.value.dialog)
        assertEquals(WalletsStep.List, controller.current)
    }

    @Test
    fun theRosterIsInvertedIntoTheAnswerThisScreenAsks() = runBlocking {
        // The store holds peer -> wallets; the screen asks wallet -> peers. Every desktop carries BOTH its
        // name and its peer_id — the name is not an identity (see SharedDesktop), and a record whose name is
        // empty must still be nameable on screen.
        val named = peer("study desktop", 0x11, setOf(walletA, walletB))
        val unnamed = peer("", 0x22, setOf(walletA))
        val directory = DeviceWalletDirectory(peers = { listOf(named, unnamed) })

        val sharing = directory.sharing()
        assertEquals(
            listOf(
                SharedDesktop("study desktop", SapFingerprint.of(named.staticPub)),
                SharedDesktop("", SapFingerprint.of(unnamed.staticPub)),
            ),
            sharing[walletA],
        )
        assertEquals(
            listOf(SharedDesktop("study desktop", SapFingerprint.of(named.staticPub))),
            sharing[walletB],
        )
    }

    @Test
    fun aWalletNoPeerIsBoundToIsAbsentFromTheInvertedMap() = runBlocking {
        val directory = DeviceWalletDirectory(peers = { listOf(peer("study desktop", 0x11, setOf(walletA))) })
        // Both halves: an empty map would satisfy the absence on its own, and an empty map is exactly the
        // answer this seam must never give.
        assertEquals(setOf(walletA), directory.sharing().keys)
        assertTrue(walletB !in directory.sharing())
    }

    @Test
    fun twoDesktopsWithTheSameNameStayDistinguishable() = runBlocking {
        // The default is ONE name for every desktop (SessionParams.DEFAULT_PEER_NAME), and once a desktop
        // advertises its own device_info the name is PEER-CHOSEN. So the name cannot be the identity on the
        // screen that answers "which machine may read this wallet".
        val first = peer("AirNox Wallet", 0x11, setOf(walletA))
        val second = peer("AirNox Wallet", 0x22, setOf(walletA))
        val directory = DeviceWalletDirectory(peers = { listOf(first, second) })
        val shared = directory.sharing().getValue(walletA)
        assertEquals(2, shared.size)
        assertTrue(shared[0].peerId != shared[1].peerId)
        assertEquals(SapFingerprint.of(second.staticPub), shared[1].peerId)
    }

    @Test
    fun anUnreadableRosterPropagatesOutOfTheDirectory() = runBlocking {
        // The directory must not soften a refusal into an empty map — the tri-state above depends on the
        // throw reaching the controller.
        val directory = DeviceWalletDirectory(peers = { throw IllegalStateException("locked") })
        var thrown: Throwable? = null
        try {
            directory.sharing()
        } catch (t: Throwable) {
            thrown = t
        }
        assertTrue(thrown is IllegalStateException)
        assertEquals("locked", thrown?.message)
    }

    @Test
    fun aRefusalWithNoMessageStillReadsAsUnavailable() = runBlocking {
        // The fallback exists for exactly this: a seam that throws without a message must not put an
        // empty sentence on screen, so OUR words stand in for the ones it did not give.
        val directory = FakeDirectory(listOf(wallet(walletA, "Main"))) { throw IllegalStateException() }
        val controller = WalletsController(directory, scope())
        val state = controller.state.value.sharing as Sharing.Unavailable
        assertEquals(UiMessage.of(R.string.wallets_sharing_unreadable), state.reason)
    }

    // A rename is held to 24 UTF-16 units where it is kept, trimmed first, never half a pair.
    @Test
    fun `a rename is cut to 24 units`() {
        val directory = FakeDirectory(listOf(wallet(walletA, "Main"))) { emptyMap() }
        val controller = WalletsController(directory, scope())

        assertTrue(controller.rename(walletA, "  " + "\u044F".repeat(30)))
        assertTrue(controller.rename(walletA, "a".repeat(23) + "\uD83D\uDE00"))

        assertEquals(listOf(walletA to "\u044F".repeat(24), walletA to "a".repeat(23)), directory.renames)
    }

    @Test
    fun `a rename reaches the directory, trimmed`() {
        val directory = FakeDirectory(listOf(wallet(walletA, "Main"), wallet(walletB, "Second"))) { emptyMap() }
        val controller = WalletsController(directory, scope())

        assertTrue(controller.rename(walletA, "  Cold storage  "))

        assertEquals(listOf(walletA to "Cold storage"), directory.renames)
        assertEquals("Cold storage", controller.state.value.walletById(walletA)?.name)
        assertEquals("the other wallet is untouched", "Second", controller.state.value.walletById(walletB)?.name)
    }

    @Test
    fun `a blank name is refused before it reaches the directory`() {
        // The name is how a user tells two wallets apart, and the only other thing on the row is a
        // fingerprint. An empty one is not a rename, it is a row that stops identifying its wallet.
        val directory = FakeDirectory(listOf(wallet(walletA, "Main"))) { emptyMap() }
        val controller = WalletsController(directory, scope())

        assertFalse(controller.rename(walletA, ""))
        assertFalse(controller.rename(walletA, "   "))
        // A name that shows nothing once cleaned is blank too.
        assertFalse(controller.rename(walletA, "\u200B"))
        assertFalse(controller.rename(walletA, "\u2800 \u3164"))
        assertTrue(directory.renames.isEmpty())
        assertEquals("Main", controller.state.value.walletById(walletA)?.name)
    }

    @Test
    fun `a rename to another wallet's name is refused, however it is spaced or cased`() {
        val directory = FakeDirectory(listOf(wallet(walletA, "Main"), wallet(walletB, "Second"))) { emptyMap() }
        val controller = WalletsController(directory, scope())

        assertFalse(controller.rename(walletA, "Second"))
        assertFalse(controller.rename(walletA, "  sECOND "))
        assertTrue(directory.renames.isEmpty())
        // A wallet's own name, in another case, is not another wallet's.
        assertTrue(controller.rename(walletA, "MAIN"))
        assertEquals(listOf(walletA to "MAIN"), directory.renames)
    }

    @Test
    fun `renaming a wallet the device does not hold is refused`() {
        val directory = FakeDirectory(listOf(wallet(walletA, "Main"))) { emptyMap() }
        val controller = WalletsController(directory, scope())

        assertFalse(controller.rename("cccccccccccccccc", "Ghost"))
        assertEquals(listOf("Main"), controller.wallets.map { it.name })
    }

    @Test
    fun `the last wallet's delete dialog never opens`() {
        // Three refusals stand on top of each other — the menu item is disabled, the dialog will not
        // open, and confirmDelete returns early. A device that lost its only wallet would leave the
        // address home with no active wallet at all.
        val directory = FakeDirectory(listOf(wallet(walletA, "Main"))) { emptyMap() }
        val controller = WalletsController(directory, scope())

        controller.askDelete(walletA)

        assertEquals(null, controller.state.value.dialog)
        controller.confirmDelete(walletA)
        assertTrue(directory.deleted.isEmpty())
    }

    @Test
    fun `a second question replaces the first rather than stacking`() {
        val directory = FakeDirectory(listOf(wallet(walletA, "Main"), wallet(walletB, "Cold"))) { emptyMap() }
        val controller = WalletsController(directory, scope())

        controller.askRename(walletA)
        controller.askDelete(walletB)

        assertEquals(WalletDialog.Delete(walletB), controller.state.value.dialog)
    }

    @Test
    fun `tapping the lit tab takes the question away with the navigation`() {
        // A modal that outlived a pop would stand over a screen the user just asked to leave, about a row
        // they can no longer see.
        val directory = FakeDirectory(listOf(wallet(walletA, "Main"), wallet(walletB, "Cold"))) { emptyMap() }
        val controller = WalletsController(directory, scope())
        controller.open(walletA)
        controller.askRename(walletA)

        controller.popToRoot()

        assertEquals(null, controller.state.value.dialog)
        assertEquals(WalletsStep.List, controller.current)
    }

    /** A pause that returns once per tick the test sends, so the delete wait moves only when the test says. */
    private class Ticks {
        val sent = Channel<Unit>(Channel.RENDEZVOUS)
        suspend fun pause(@Suppress("UNUSED_PARAMETER") ms: Long) = sent.receive()
        fun tick(n: Int = 1) = repeat(n) { sent.trySend(Unit) }
    }

    private fun twoWallets() = FakeDirectory(listOf(wallet(walletA, "Main"), wallet(walletB, "Cold"))) { emptyMap() }

    @Test
    fun `the delete question's answer waits ten seconds, then deletes`() {
        val ticks = Ticks()
        val directory = twoWallets()
        val c = WalletsController(directory, scope(), pause = ticks::pause)
        c.open(walletA)
        c.askDelete(walletA)

        c.deleteConfirmed()
        ticks.tick(9)
        assertEquals(9_000L, c.state.value.deleteWaitedMs)
        assertEquals(1, DeleteCountdown.remainingSeconds(c.state.value.deleteWaitedMs))
        c.deleteConfirmed()
        assertTrue("an answer before the wait is out does nothing", directory.deleted.isEmpty())
        assertEquals(WalletDialog.Delete(walletA), c.state.value.dialog)

        ticks.tick()
        assertEquals(DeleteCountdown.TOTAL_MS, c.state.value.deleteWaitedMs)
        c.deleteConfirmed()
        assertEquals(listOf(walletA), directory.deleted)
        assertNull(c.state.value.dialog)
        assertEquals(WalletsStep.List, c.current)
    }

    @Test
    fun `a delete that did not happen says why on the list, and the next delete clears it`() {
        val directory = twoWallets()
        val c = WalletsController(directory, scope())
        val refused = UiMessage.of(R.string.wallets_delete_refused_grants, "Main")
        directory.refusal = refused
        c.confirmDelete(walletA)
        assertEquals(WalletsStep.List, c.current)
        assertEquals(refused, c.state.value.deleteRefusal)

        directory.refusal = null
        c.confirmDelete(walletA)
        assertNull("a delete that landed says nothing", c.state.value.deleteRefusal)
    }

    @Test
    fun `a wallet whose delete is running counts as gone, so deletes in flight never take the last one`() {
        val walletC = "cccccccccccccccc"
        val directory = FakeDirectory(
            listOf(wallet(walletA, "Main"), wallet(walletB, "Cold"), wallet(walletC, "Spare")),
        ) { emptyMap() }
        val roster = kotlinx.coroutines.CompletableDeferred<Unit>()
        directory.hold = roster
        val c = WalletsController(directory, scope())
        c.confirmDelete(walletA)
        c.confirmDelete(walletA)
        assertEquals("a delete in flight is not started again", listOf(walletA), directory.deleted)
        assertTrue("two wallets are left to choose from", c.canDelete)

        c.confirmDelete(walletB)
        assertEquals(setOf(walletA, walletB), c.state.value.deleting)
        assertFalse("the third wallet is now the last one", c.canDelete)
        assertFalse(c.state.value.canDelete)
        c.askDelete(walletC)
        assertNull("its question does not open", c.state.value.dialog)
        c.confirmDelete(walletC)
        assertEquals(listOf(walletA, walletB), directory.deleted)

        roster.complete(Unit)
        assertTrue("the answers end the count", c.state.value.deleting.isEmpty())
        assertTrue("all three are still held here, so a delete may go again", c.canDelete)
    }

    @Test
    fun `a screen built while a delete runs still counts it, so the delete cannot take the last wallet`() {
        WalletStore.add(walletA, "Main", "12 words", ByteArray(0), imported = false)
        WalletStore.add(walletB, "Cold", "24 words", ByteArray(0), imported = false)
        val roster = CompletableDeferred<Unit>()
        val forgotten = mutableListOf<String>()
        // A screen builds its own directory, as the host's fragment does.
        fun directory() = DeviceWalletDirectory(
            peers = { emptyList() },
            dropGrants = { roster.await() },
            forget = { forgotten += it },
            seedOpen = { false },
            opens = flowOf(0),
        )
        val first = CoroutineScope(Dispatchers.Unconfined)
        try {
            WalletsController(directory(), first).confirmDelete(walletA)
            first.coroutineContext.job.cancel() // a tab switch or a rotation takes the view, its controller with it

            val again = WalletsController(directory(), scope())
            assertEquals(setOf(walletA), again.state.value.deleting)
            assertFalse("the wallet left is the last one", again.canDelete)
            assertFalse(again.state.value.canDelete)
            again.askDelete(walletB)
            assertNull("its question does not open", again.state.value.dialog)
            again.confirmDelete(walletB)

            roster.complete(Unit)
            assertEquals("only the first delete ran, to its end", listOf(walletA), forgotten)
            assertTrue("its answer ends the count", again.state.value.deleting.isEmpty())
        } finally {
            roster.complete(Unit)
            WalletStore.remove(walletA)
            WalletStore.remove(walletB)
        }
    }

    @Test
    fun `a delete counts as running before its confirm returns, whatever runs the screen's coroutines`() {
        val queued = ArrayDeque<Runnable>()
        val later = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                queued.add(block)
            }
        }
        val walletC = "cccccccccccccccc"
        val directory = FakeDirectory(
            listOf(wallet(walletA, "Main"), wallet(walletB, "Cold"), wallet(walletC, "Spare")),
        ) { emptyMap() }
        val roster = CompletableDeferred<Unit>()
        directory.hold = roster
        val c = WalletsController(directory, CoroutineScope(later))
        c.confirmDelete(walletA)
        c.confirmDelete(walletB)
        assertEquals("both started before anything queued ran", listOf(walletA, walletB), directory.deleted)
        assertFalse("the third wallet is now the last one", c.canDelete)
        assertFalse(
            "a screen built now says so before its own coroutines run",
            WalletsController(directory, CoroutineScope(later)).state.value.canDelete,
        )

        roster.complete(Unit)
        while (queued.isNotEmpty()) queued.removeFirst().run()
        assertTrue("the answers end the count", c.state.value.deleting.isEmpty())
        assertTrue(c.canDelete)
    }

    @Test
    fun `a delete question for a wallet already being deleted does not open, and one already open closes`() {
        val walletC = "cccccccccccccccc"
        val directory = FakeDirectory(
            listOf(wallet(walletA, "Main"), wallet(walletB, "Cold"), wallet(walletC, "Spare")),
        ) { emptyMap() }
        val roster = CompletableDeferred<Unit>()
        directory.hold = roster
        val c = WalletsController(directory, scope())
        c.confirmDelete(walletA)
        c.askDelete(walletA)
        assertNull("no question for a wallet on its way out", c.state.value.dialog)

        c.askDelete(walletB)
        assertEquals(WalletDialog.Delete(walletB), c.state.value.dialog)
        WalletsController(directory, scope()).confirmDelete(walletB) // another screen of the same store
        c.confirmDelete(walletB)
        assertNull("the question closes rather than keep a confirm that does nothing", c.state.value.dialog)
        assertEquals(listOf(walletA, walletB), directory.deleted)
        roster.complete(Unit)
    }

    @Test
    fun `the wait stops when its question goes, and starts again with the next`() {
        val ticks = Ticks()
        val directory = twoWallets()
        val c = WalletsController(directory, scope(), pause = ticks::pause)
        c.askDelete(walletA)
        ticks.tick(5)
        assertEquals(5_000L, c.state.value.deleteWaitedMs)

        c.dismissDialog()
        ticks.tick(5)
        assertEquals("a dismissed question no longer counts", 0L, c.state.value.deleteWaitedMs)

        c.askDelete(walletB)
        assertEquals(0L, c.state.value.deleteWaitedMs)
        ticks.tick(9)
        c.deleteConfirmed()
        assertTrue("the second question waits its own ten seconds", directory.deleted.isEmpty())
        ticks.tick()
        c.deleteConfirmed()
        assertEquals(listOf(walletB), directory.deleted)
    }

    @Test
    fun `a delete answer with no delete question deletes nothing`() {
        val ticks = Ticks()
        val directory = twoWallets()
        val c = WalletsController(directory, scope(), pause = ticks::pause)
        c.askRename(walletA)
        ticks.tick(10)

        c.deleteConfirmed()

        assertTrue(directory.deleted.isEmpty())
        assertEquals(WalletDialog.Rename(walletA), c.state.value.dialog)
    }

    @Test
    fun `a wallet that goes takes its question and its detail with it`() {
        val directory = twoWallets()
        val c = WalletsController(directory, scope())
        c.open(walletA)
        c.askRename(walletA)

        directory.held.removeAll { it.id == walletA }
        directory.changed.tryEmit(Unit)

        assertNull(c.state.value.dialog)
        assertEquals(WalletsStep.List, c.current)
        assertEquals(listOf(walletB), c.state.value.wallets.map { it.id })
    }

    @Test
    fun `a change that keeps the asked wallet keeps its delete question and its wait`() {
        val ticks = Ticks()
        val directory = twoWallets()
        val c = WalletsController(directory, scope(), pause = ticks::pause)
        c.askDelete(walletA)
        ticks.tick(4)

        // A re-read after a sync: the asked wallet is still held, itself and the other one changed.
        directory.held[0] = directory.held[0].copy(seedOpen = false)
        directory.held[1] = directory.held[1].copy(name = "Savings")
        directory.changed.tryEmit(Unit)

        assertEquals(WalletDialog.Delete(walletA), c.state.value.dialog)
        assertEquals("the wait goes on, not from the start", 4_000L, c.state.value.deleteWaitedMs)
        assertEquals(listOf("Main", "Savings"), c.state.value.wallets.map { it.name })
    }

    @Test
    fun `a restored delete question is asked again with a fresh wait`() {
        val ticks = Ticks()
        val directory = twoWallets()
        val c = WalletsController(directory, scope(), pause = ticks::pause, restored = WalletDialog.Delete(walletA))

        assertEquals(WalletDialog.Delete(walletA), c.state.value.dialog)
        assertEquals("a new showing waits from the start", 0L, c.state.value.deleteWaitedMs)
        ticks.tick(9)
        c.deleteConfirmed()
        assertTrue("nine seconds are not ten", directory.deleted.isEmpty())
        ticks.tick(1)
        c.deleteConfirmed()
        assertEquals(listOf(walletA), directory.deleted)
    }

    @Test
    fun `a restored question whose wallet is gone or not deletable is not asked again`() {
        val gone = "cccccccccccccccc"
        val two = WalletsController(twoWallets(), scope(), restored = WalletDialog.Delete(gone))
        assertNull("no longer listed", two.state.value.dialog)
        val renamed = WalletsController(twoWallets(), scope(), restored = WalletDialog.Rename(gone))
        assertNull("no longer listed", renamed.state.value.dialog)

        val one = FakeDirectory(listOf(wallet(walletA, "Main"))) { emptyMap() }
        val last = WalletsController(one, scope(), restored = WalletDialog.Delete(walletA))
        assertNull("the last wallet is never asked about", last.state.value.dialog)
        val kept = WalletsController(one, scope(), restored = WalletDialog.Rename(walletA))
        assertEquals(WalletDialog.Rename(walletA), kept.state.value.dialog)
    }

    @Test
    fun `a restored delete question over a wallet already being deleted is not asked again`() {
        val walletC = "cccccccccccccccc"
        val directory = FakeDirectory(
            listOf(wallet(walletA, "Main"), wallet(walletB, "Cold"), wallet(walletC, "Spare")),
        ) { emptyMap() }
        directory.inFlight.value = setOf(walletA)
        // Two wallets stay, so the device could lose one more: only A's own delete rules its question out.
        val c = WalletsController(directory, scope(), restored = WalletDialog.Delete(walletA))
        assertNull("no question over a wallet on its way out", c.state.value.dialog)
        val other = WalletsController(directory, scope(), restored = WalletDialog.Delete(walletB))
        assertEquals(WalletDialog.Delete(walletB), other.state.value.dialog)
    }

    @Test
    fun `the host's question follows the open question and closes with its answer or its Keep`() {
        val ticks = Ticks()
        val directory = twoWallets()
        val held = OpenWalletQuestion()
        val c = WalletsController(directory, scope(), pause = ticks::pause, openQuestion = held)
        assertNull(held.question)

        c.askDelete(walletA)
        assertEquals(WalletDialog.Delete(walletA), held.question)
        c.dismissDialog()
        assertNull("Keep", held.question)

        c.askRename(walletA)
        assertEquals(WalletDialog.Rename(walletA), held.question)
        assertTrue(c.rename(walletA, "Savings"))
        assertNull("a rename's answer", held.question)

        c.askDelete(walletB)
        ticks.tick(10)
        c.deleteConfirmed()
        assertEquals(listOf(walletB), directory.deleted)
        assertNull("a delete's answer", held.question)
    }

    @Test
    fun `the host's question goes with its wallet`() {
        val directory = twoWallets()
        val held = OpenWalletQuestion()
        val c = WalletsController(directory, scope(), openQuestion = held)
        c.askDelete(walletA)

        directory.held.removeAt(0)
        directory.changed.tryEmit(Unit)

        assertNull(c.state.value.dialog)
        assertNull(held.question)
    }

    @Test
    fun `a view that ends unanswered leaves the host's question, and the next view asks it with a fresh wait`() {
        val ticks = Ticks()
        val directory = twoWallets()
        val held = OpenWalletQuestion()
        val first = CoroutineScope(Dispatchers.Unconfined)
        WalletsController(directory, first, pause = ticks::pause, openQuestion = held).askDelete(walletA)
        ticks.tick(4)
        first.coroutineContext.job.cancel()
        assertEquals(WalletDialog.Delete(walletA), held.question)

        val next = WalletsController(directory, scope(), pause = ticks::pause, openQuestion = held)
        assertEquals(WalletDialog.Delete(walletA), next.state.value.dialog)
        assertEquals(0L, next.state.value.deleteWaitedMs)
        ticks.tick(2)
        assertEquals(2_000L, next.state.value.deleteWaitedMs)
    }

    @Test
    fun `a change elsewhere and a rename here both reach the state`() {
        val directory = twoWallets()
        val c = WalletsController(directory, scope())
        assertEquals(listOf("Main", "Cold"), c.state.value.wallets.map { it.name })

        directory.held[1] = directory.held[1].copy(seedOpen = false)
        assertTrue("nothing said it changed yet", c.state.value.wallets[1].seedOpen)
        directory.changed.tryEmit(Unit)
        assertFalse(c.state.value.wallets[1].seedOpen)

        c.askRename(walletA)
        assertTrue(c.rename(walletA, "Savings"))
        assertEquals(listOf("Savings", "Cold"), c.state.value.wallets.map { it.name })
        assertNull(c.state.value.dialog)
    }

    @Test
    fun `the state's delete offer follows the wallets it holds`() {
        val directory = twoWallets()
        val c = WalletsController(directory, scope())
        assertTrue(c.state.value.canDelete)

        directory.held.removeAll { it.id == walletB }
        directory.changed.tryEmit(Unit)

        assertFalse(c.state.value.canDelete)
        assertEquals("Main", c.state.value.walletById(walletA)?.name)
        assertNull(c.state.value.walletById(walletB))
    }

    @Test
    fun `a tap on the lit tab is a changed counter, never the value it arrived with`() {
        val signal = MutableStateFlow(7)
        val c = WalletsController(twoWallets(), scope(), popToRootSignal = signal)
        c.open(walletA)
        c.askRename(walletA)

        signal.value = 7
        assertEquals(WalletsStep.Detail(walletA), c.current)

        signal.value = 8
        assertEquals(WalletsStep.List, c.current)
        assertNull(c.state.value.dialog)
        assertFalse(c.canGoBack)
    }

    @Test
    fun `the wallets the last sync asked for while locked are in the state`() {
        val asked = MutableStateFlow(setOf(walletB))
        val c = WalletsController(twoWallets(), scope(), askedWhileLocked = asked)
        assertEquals(setOf(walletB), c.state.value.askedWhileLocked)

        asked.value = emptySet()

        assertEquals(emptySet<String>(), c.state.value.askedWhileLocked)
    }

    @Test
    fun `a name is offered for a rename only when the rename would keep it`() {
        val c = WalletsController(twoWallets(), scope())

        assertFalse(c.canRenameTo(walletA, ""))
        assertFalse(c.canRenameTo(walletA, "   "))
        assertFalse(c.canRenameTo(walletA, "\u200B\u2060"))
        assertTrue(c.canRenameTo(walletA, " a "))
        assertTrue(c.canRenameTo(walletA, "\u044F".repeat(30)))
        // Another wallet's name is not offered; the wallet's own, in another case, is.
        assertFalse(c.canRenameTo(walletA, " cOLD "))
        assertTrue(c.canRenameTo(walletA, "MAIN"))
        assertTrue(c.nameTaken(walletA, "cold"))
        assertFalse(c.nameTaken(walletB, "cold"))
        assertFalse(c.nameTaken(walletA, "main"))
    }

    @Test
    fun `back from the list is not the screen's to take`() {
        val c = WalletsController(twoWallets(), scope())
        assertFalse(c.canGoBack)
        c.back()
        assertEquals(WalletsStep.List, c.current)

        c.open(walletB)
        assertTrue(c.canGoBack)
        c.back()
        assertEquals(WalletsStep.List, c.current)
        assertFalse(c.canGoBack)
    }

    @Test
    fun `the device directory changes with the wallet store and with the open seeds`() = runBlocking {
        val opens = MutableStateFlow(0)
        val directory = DeviceWalletDirectory(seedOpen = { true }, opens = opens)
        val seen = Channel<Unit>(Channel.UNLIMITED)
        val watching = launch(Dispatchers.Default) { directory.changes.collect { seen.send(Unit) } }
        try {
            withTimeout(WAIT_MS) { seen.receive() } // the first value, at once
            opens.value = 1
            withTimeout(WAIT_MS) { seen.receive() } // a seed opened or closed
            WalletStore.add(walletA, "Main", "12 words", ByteArray(0), imported = false)
            withTimeout(WAIT_MS) { seen.receive() } // a wallet added
        } finally {
            watching.cancel()
            WalletStore.remove(walletA)
        }
    }

    @Test
    fun `the counter's value on arrival is not a tap even when it is read after a step was taken`() {
        // A screen's scope may start its collectors after the person's first tap: the value the counter arrived with
        // must still not pop the detail that tap opened.
        val queued = ArrayDeque<Runnable>()
        val later = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                queued.add(block)
            }
        }
        val signal = MutableStateFlow(7)
        val c = WalletsController(twoWallets(), CoroutineScope(later), popToRootSignal = signal)
        c.open(walletA)

        while (queued.isNotEmpty()) queued.removeFirst().run()

        assertEquals(WalletsStep.Detail(walletA), c.current)
        signal.value = 8
        while (queued.isNotEmpty()) queued.removeFirst().run()
        assertEquals(WalletsStep.List, c.current)
    }

    private companion object {
        const val WAIT_MS = 5_000L
    }
}
