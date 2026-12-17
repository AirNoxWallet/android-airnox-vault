package app.airnox.vault.ui.settings

import app.airnox.vault.data.AutoLockPolicy
import app.airnox.vault.data.QrFrameTime
import app.airnox.vault.transport.QrBacking
import app.airnox.vault.ui.theme.ThemeMode
import app.airnox.vault.journal.JournalResize
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Settings screen's presenter: its state follows the stored choices, each choice is written through the
 * seams, and the frame time is written once per drag, at release, on the control's step; a move with no drag is
 * written at once. */
class SettingsControllerTest {

    private class StoreSeams : SettingsSeams {
        override val themeMode = MutableStateFlow(ThemeMode.AUTO)
        override val autoLock = MutableStateFlow(AutoLockPolicy.AFTER_1_MIN)
        override val qrBacking = MutableStateFlow(QrBacking.WHITE)
        override val qrFrameMs = MutableStateFlow(300L)
        override val linkOpen = MutableStateFlow(false)
        override val journalCapacity = MutableStateFlow(1024)
        var removable: Long? = 0L
        var inForce: Int? = null
        var gate: CompletableDeferred<Unit>? = null
        val resizes = mutableListOf<Pair<Int, Long?>>()
        val sizeWrites = mutableListOf<Int>()
        // As the journal judges a size: by the one in force there, which the screen may not show yet.
        override suspend fun resizeJournal(entries: Int, atMost: Long?): JournalResize {
            resizes += entries to atMost
            gate?.await()
            if (entries < (inForce ?: journalCapacity.value) && atMost != null) {
                val n = removable
                if (n == null || n > atMost) return JournalResize.Ask(n)
            }
            inForce = entries
            return JournalResize.Done
        }
        // As the settings store writes: an edit cancelled with its caller is not made.
        override suspend fun setJournalCapacity(entries: Int) {
            currentCoroutineContext().ensureActive()
            sizeWrites += entries
            journalCapacity.value = entries
        }
        override val carriedLanguages = listOf("en-US", "ru", "en-XA", "uk")
        var language = ""
        val languageWrites = mutableListOf<String>()
        val frameWrites = mutableListOf<Long>()
        var backs = 0
        override suspend fun setThemeMode(mode: ThemeMode) {
            themeMode.value = mode
        }
        override suspend fun setAutoLock(policy: AutoLockPolicy) {
            autoLock.value = policy
        }
        override suspend fun setQrBacking(backing: QrBacking) {
            qrBacking.value = backing
        }
        override suspend fun setQrFrameMs(ms: Long) {
            frameWrites += ms
            qrFrameMs.value = ms
        }
        override fun appLanguage() = language
        override fun setAppLanguage(tag: String) {
            languageWrites += tag
            language = tag
        }
        override fun back() {
            backs++
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val seams = StoreSeams()
    private val controller = SettingsController(seams, scope)

    @After
    fun tearDown() = scope.cancel()

    /** The state with the carried languages aside: the stored choices alone. */
    private fun choices() = controller.current.copy(languages = emptyList())

    @Test
    fun theStateFollowsTheStoredChoices() {
        assertEquals(SettingsState(ThemeMode.AUTO, AutoLockPolicy.AFTER_1_MIN, QrBacking.WHITE, 300L), choices())
        seams.themeMode.value = ThemeMode.DARK
        seams.autoLock.value = AutoLockPolicy.MANUAL
        seams.qrBacking.value = QrBacking.DIM
        seams.qrFrameMs.value = 750L
        assertEquals(SettingsState(ThemeMode.DARK, AutoLockPolicy.MANUAL, QrBacking.DIM, 750L), choices())
    }

    @Test
    fun eachChoiceIsWrittenThroughTheSeams() {
        controller.chooseTheme(ThemeMode.LIGHT)
        controller.chooseAutoLock(AutoLockPolicy.IMMEDIATELY)
        controller.chooseQrBacking(QrBacking.SOFT)
        assertEquals(ThemeMode.LIGHT, seams.themeMode.value)
        assertEquals(AutoLockPolicy.IMMEDIATELY, seams.autoLock.value)
        assertEquals(QrBacking.SOFT, seams.qrBacking.value)
        assertEquals(SettingsState(ThemeMode.LIGHT, AutoLockPolicy.IMMEDIATELY, QrBacking.SOFT, 300L), choices())
    }

    @Test
    fun aDragIsWrittenOnceAtReleaseOnItsStep() {
        controller.frameDragStarted()
        controller.frameMoved(412L)
        assertEquals("the readout follows the thumb, on its step", 400L, controller.current.qrFrameMs)
        controller.frameMoved(1_337L)
        assertEquals(1_350L, controller.current.qrFrameMs)
        assertTrue("nothing is written while the finger is down", seams.frameWrites.isEmpty())
        controller.frameReleased()
        assertEquals(listOf(1_350L), seams.frameWrites)
        assertEquals(1_350L, controller.current.qrFrameMs)
    }

    @Test
    fun aMoveWithNoDragIsWrittenAtOnceOnItsStep() {
        controller.frameMoved(512L)
        assertEquals(listOf(500L), seams.frameWrites)
        assertEquals(500L, controller.current.qrFrameMs)
        controller.frameMoved(QrFrameTime.MAX_MS + 1)
        assertEquals(listOf(500L, QrFrameTime.MAX_MS), seams.frameWrites)
    }

    @Test
    fun aReleaseWithNoDragWritesNothing() {
        controller.frameReleased()
        controller.frameDragStarted()
        controller.frameReleased()
        controller.frameReleased()
        assertEquals("one drag, one write", listOf(300L), seams.frameWrites)
    }

    @Test
    fun aStoredValueDuringADragGivesWayToTheFinger() {
        controller.frameDragStarted()
        controller.frameMoved(900L)
        seams.qrFrameMs.value = 200L
        assertEquals("the thumb is the finger's", 900L, controller.current.qrFrameMs)
        controller.frameReleased()
        assertEquals(listOf(900L), seams.frameWrites)
        seams.qrFrameMs.value = 650L
        assertEquals("after the drag the store leads again", 650L, controller.current.qrFrameMs)
    }

    @Test
    fun theLanguagesAreTheCarriedOnesAndTheLanguageIsTheAppsOwn() {
        assertEquals(listOf("en-US", "ru", "uk"), controller.current.languages)
        assertEquals("", controller.current.language)
        seams.language = "ru"
        val again = SettingsController(seams, scope)
        assertEquals("ru", again.current.language)
    }

    @Test
    fun aCarriedLanguageOrTheSystemsIsSetAndShown() {
        controller.chooseLanguage("uk")
        assertEquals("uk", controller.current.language)
        controller.chooseLanguage("")
        assertEquals(listOf("uk", ""), seams.languageWrites)
        assertEquals("", controller.current.language)
    }

    @Test
    fun theLanguageInForceOrOneNotCarriedIsNotSetAgain() {
        controller.chooseLanguage("")
        controller.chooseLanguage("en-XA")
        controller.chooseLanguage("fr")
        assertEquals(emptyList<String>(), seams.languageWrites)
        controller.chooseLanguage("ru")
        controller.chooseLanguage("ru")
        assertEquals(listOf("ru"), seams.languageWrites)
    }

    @Test
    fun whileALinkIsOpenNeitherTheThemeNorTheLanguageIsTaken() {
        seams.linkOpen.value = true
        assertTrue(controller.current.linkOpen)
        controller.chooseTheme(ThemeMode.DARK)
        controller.chooseLanguage("ru")
        assertEquals(ThemeMode.AUTO, seams.themeMode.value)
        assertEquals(emptyList<String>(), seams.languageWrites)
        assertEquals("", controller.current.language)
        controller.chooseAutoLock(AutoLockPolicy.MANUAL)
        controller.chooseQrBacking(QrBacking.DIM)
        assertEquals("the rest is not held", AutoLockPolicy.MANUAL, seams.autoLock.value)
        assertEquals(QrBacking.DIM, seams.qrBacking.value)
        seams.linkOpen.value = false
        controller.chooseTheme(ThemeMode.DARK)
        controller.chooseLanguage("ru")
        assertEquals("taken once the link has closed", ThemeMode.DARK, seams.themeMode.value)
        assertEquals(listOf("ru"), seams.languageWrites)
    }

    @Test
    fun backGoesToTheHost() {
        controller.back()
        controller.back()
        assertEquals(2, seams.backs)
    }

    @Test
    fun nothingIsReadOrWrittenOnceTheScreenHasGone() {
        scope.cancel()
        seams.qrBacking.value = QrBacking.DIM
        assertEquals("nothing read", QrBacking.WHITE, controller.current.qrBacking)
        controller.chooseTheme(ThemeMode.LIGHT)
        controller.chooseAutoLock(AutoLockPolicy.MANUAL)
        controller.chooseQrBacking(QrBacking.SOFT)
        controller.chooseLanguage("ru")
        controller.frameMoved(900L)
        assertEquals("nothing written", ThemeMode.AUTO, seams.themeMode.value)
        assertEquals(emptyList<String>(), seams.languageWrites)
        assertEquals(AutoLockPolicy.AFTER_1_MIN, seams.autoLock.value)
        assertEquals(QrBacking.DIM, seams.qrBacking.value)
        assertTrue(seams.frameWrites.isEmpty())
    }

    @Test
    fun aLargerJournalSizeIsWrittenAtOnceAndMayDeleteNothing() {
        controller.chooseJournalSize(4096)
        assertEquals(listOf(4096 to 0L), seams.resizes)
        assertEquals(listOf(4096), seams.sizeWrites)
        assertEquals(4096, controller.current.journalCapacity)
        assertEquals(null, controller.current.shrink)
    }

    @Test
    fun aSmallerSizeThatDeletesEntriesIsAskedAboutAndWrittenOnlyOnTheYes() {
        seams.journalCapacity.value = 8192
        seams.removable = 3072L
        controller.chooseJournalSize(2048)
        assertEquals("first allowed to delete nothing", listOf(2048 to 0L), seams.resizes)
        assertEquals(JournalShrink(2048, 3072L), controller.current.shrink)
        assertEquals("nothing written before the yes", emptyList<Int>(), seams.sizeWrites)
        controller.chooseJournalSize(1024)
        assertEquals("a second choice waits for the answer", 1, seams.resizes.size)
        controller.confirmShrink()
        assertEquals("the yes allows the count it was shown", 2048 to 3072L, seams.resizes.last())
        assertEquals(listOf(2048), seams.sizeWrites)
        assertEquals(null, controller.current.shrink)
        controller.confirmShrink()
        assertEquals("one yes, one write", listOf(2048), seams.sizeWrites)
    }

    @Test
    fun aCountThatGrewBeforeTheYesIsAskedAboutAgainAndNothingIsWritten() {
        seams.journalCapacity.value = 2048
        seams.removable = 64L
        controller.chooseJournalSize(1024)
        assertEquals(JournalShrink(1024, 64L), controller.current.shrink)
        seams.removable = 128L // entries arrived while the question stood
        controller.confirmShrink()
        assertEquals(1024 to 64L, seams.resizes.last())
        assertEquals(JournalShrink(1024, 128L), controller.current.shrink)
        assertEquals(emptyList<Int>(), seams.sizeWrites)
        controller.confirmShrink()
        assertEquals(1024 to 128L, seams.resizes.last())
        assertEquals(listOf(1024), seams.sizeWrites)
    }

    @Test
    fun theSizeIsJudgedByTheJournalNotByTheOneShown() {
        seams.inForce = 8192 // the store has not answered: the row still shows 1024
        seams.removable = 3072L
        controller.chooseJournalSize(2048)
        assertEquals(JournalShrink(2048, 3072L), controller.current.shrink)
        assertEquals(emptyList<Int>(), seams.sizeWrites)
        controller.cancelShrink()
        controller.chooseJournalSize(1024)
        assertEquals("the size shown is chosen again, and still judged", 1024 to 0L, seams.resizes.last())
        assertEquals(emptyList<Int>(), seams.sizeWrites)
    }

    @Test
    fun theSizeIsHeldWhileOneIsApplied() {
        seams.gate = CompletableDeferred()
        controller.chooseJournalSize(4096)
        assertTrue("the row is held", controller.current.applyingSize)
        controller.chooseJournalSize(8192)
        assertEquals("no second size while one is applied", listOf(4096 to 0L), seams.resizes)
        seams.gate!!.complete(Unit)
        assertFalse("the row is free again", controller.current.applyingSize)
        assertEquals(listOf(4096), seams.sizeWrites)
        controller.chooseJournalSize(8192)
        assertEquals(listOf(4096, 8192), seams.sizeWrites)
    }

    @Test
    fun theRowIsHeldWhileAConfirmedSizeIsAppliedAndFreedWhenAsked() {
        seams.journalCapacity.value = 2048
        seams.removable = 64L
        controller.chooseJournalSize(1024)
        assertFalse("a question does not hold the row", controller.current.applyingSize)
        seams.gate = CompletableDeferred()
        controller.confirmShrink()
        assertTrue(controller.current.applyingSize)
        seams.gate!!.complete(Unit)
        assertFalse(controller.current.applyingSize)
        assertEquals(listOf(1024), seams.sizeWrites)
    }

    @Test
    fun aSizeAppliedWhenTheScreenGoesIsStillStored() {
        seams.journalCapacity.value = 2048
        seams.removable = 64L
        controller.chooseJournalSize(1024)
        seams.gate = CompletableDeferred()
        controller.confirmShrink()
        scope.cancel() // Back, a rotation or the lock while the journal applies it
        seams.gate!!.complete(Unit)
        assertEquals("the size the journal now holds is stored", listOf(1024), seams.sizeWrites)
    }

    @Test
    fun aRaiseAppliedWhenTheScreenGoesIsStillStored() {
        seams.gate = CompletableDeferred()
        controller.chooseJournalSize(8192)
        scope.cancel()
        seams.gate!!.complete(Unit)
        assertEquals(listOf(8192), seams.sizeWrites)
    }

    @Test
    fun cancelKeepsTheSize() {
        seams.journalCapacity.value = 2048
        seams.removable = 64L
        controller.chooseJournalSize(1024)
        assertEquals(JournalShrink(1024, 64L), controller.current.shrink)
        controller.cancelShrink()
        assertEquals(null, controller.current.shrink)
        controller.confirmShrink()
        assertEquals(emptyList<Int>(), seams.sizeWrites)
        assertEquals(2048, controller.current.journalCapacity)
    }

    @Test
    fun aSmallerSizeThatDeletesNothingNowIsWrittenAtOnce() {
        seams.journalCapacity.value = 2048
        seams.removable = 0L
        controller.chooseJournalSize(1024)
        assertEquals(listOf(1024), seams.sizeWrites)
        assertEquals(null, controller.current.shrink)
    }

    @Test
    fun aCountThatCannotBeToldIsStillAskedAboutAndItsYesAllowsAny() {
        seams.journalCapacity.value = 2048
        seams.removable = null
        controller.chooseJournalSize(1024)
        assertEquals(JournalShrink(1024, null), controller.current.shrink)
        assertEquals(emptyList<Int>(), seams.sizeWrites)
        controller.confirmShrink()
        assertEquals(1024 to null, seams.resizes.last())
        assertEquals(listOf(1024), seams.sizeWrites)
    }

    @Test
    fun aSizeNotOfferedIsIgnored() {
        controller.chooseJournalSize(3000)
        controller.chooseJournalSize(512)
        assertEquals(emptyList<Int>(), seams.sizeWrites)
        assertEquals(emptyList<Pair<Int, Long?>>(), seams.resizes)
    }
}
