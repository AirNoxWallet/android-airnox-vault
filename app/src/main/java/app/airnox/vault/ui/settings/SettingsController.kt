package app.airnox.vault.ui.settings

import app.airnox.vault.data.AutoLockPolicy
import app.airnox.vault.data.QrFrameTime
import app.airnox.vault.journal.ActionJournal
import app.airnox.vault.journal.JournalCapacity
import app.airnox.vault.journal.JournalResize
import app.airnox.vault.text.AppLanguages
import app.airnox.vault.transport.QrBacking
import app.airnox.vault.ui.theme.ThemeMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the Settings screen reads and writes, given by its host: the stored choices as flows, their writers, the
 * app's language and the languages the build carries, whether a link to a desktop is open, and the way off the
 * screen. */
interface SettingsSeams {
    val themeMode: Flow<ThemeMode>
    val autoLock: Flow<AutoLockPolicy>
    val qrBacking: Flow<QrBacking>
    val qrFrameMs: Flow<Long>

    /** How many entries the journal keeps, one of [JournalCapacity.CHOICES]. */
    val journalCapacity: Flow<Int>

    /** A link to a desktop is open: a theme or a language change, which rebuilds the activity, waits for its end. */
    val linkOpen: Flow<Boolean>

    /** The language tags of the build's locale config, as it lists them. */
    val carriedLanguages: List<String>

    /** The app's own language, a language tag; empty while it follows the system's. */
    fun appLanguage(): String

    /** Makes [tag] the app's language, or the system's when empty; the activity is rebuilt in it. */
    fun setAppLanguage(tag: String)
    suspend fun setThemeMode(mode: ThemeMode)
    suspend fun setAutoLock(policy: AutoLockPolicy)
    suspend fun setQrBacking(backing: QrBacking)
    suspend fun setQrFrameMs(ms: Long)

    /** Applies [entries] as the journal's size, counting and deleting in one step: done when it deletes at most
     * [atMost] of the oldest entries now (any number when null), else the count to ask about
     * ([ActionJournal.resize]). */
    suspend fun resizeJournal(entries: Int, atMost: Long?): JournalResize

    /** Stores [entries] as the journal's size, once it is in force. */
    suspend fun setJournalCapacity(entries: Int)

    /** Leaves the screen for the workspace. */
    fun back()
}

/** A smaller journal size waiting for the person's yes: [entries], and the [removed] oldest entries it deletes now. */
data class JournalShrink(val entries: Int, val removed: Long?)

/** What the Settings screen shows: each stored choice, the frame time its readout and thumb are at, the app's
 * [language] (empty for the system's) among the [languages] the build carries ([AppLanguages.choices]), and
 * whether a link is open ([linkOpen]), which holds the theme and the language where they are. */
data class SettingsState(
    val themeMode: ThemeMode = ThemeMode.AUTO,
    val autoLock: AutoLockPolicy = AutoLockPolicy.AFTER_1_MIN,
    val qrBacking: QrBacking = QrBacking.WHITE,
    val qrFrameMs: Long = QrFrameTime.DEFAULT_MS,
    val language: String = "",
    val languages: List<String> = emptyList(),
    val linkOpen: Boolean = false,
    val journalCapacity: Int = JournalCapacity.DEFAULT,
    val shrink: JournalShrink? = null,
    val applyingSize: Boolean = false,
)

/** The Settings screen's presenter: [state] follows the stored choices, and each choice the person makes is
 * written through [seams] in [scope]. The frame time follows the thumb while a finger drags it and is written
 * once, when the finger lifts; a move with no drag (a key, a screen reader) is written at once. */
class SettingsController(private val seams: SettingsSeams, private val scope: CoroutineScope) {
    private val mutable = MutableStateFlow(
        SettingsState(language = seams.appLanguage(), languages = AppLanguages.choices(seams.carriedLanguages)),
    )
    private var dragging = false

    val state: StateFlow<SettingsState> = mutable.asStateFlow()
    val current: SettingsState get() = state.value

    init {
        scope.launch { seams.themeMode.collect { mode -> mutable.update { it.copy(themeMode = mode) } } }
        scope.launch { seams.autoLock.collect { policy -> mutable.update { it.copy(autoLock = policy) } } }
        scope.launch { seams.qrBacking.collect { backing -> mutable.update { it.copy(qrBacking = backing) } } }
        scope.launch {
            seams.qrFrameMs.collect { stored -> if (!dragging) mutable.update { it.copy(qrFrameMs = stored) } }
        }
        scope.launch { seams.linkOpen.collect { open -> mutable.update { it.copy(linkOpen = open) } } }
        scope.launch { seams.journalCapacity.collect { n -> mutable.update { it.copy(journalCapacity = n) } } }
    }

    /** The journal size [entries], judged by the journal, not by the size shown: written at once when it deletes
     * nothing now, else asked about ([SettingsState.shrink]). */
    fun chooseJournalSize(entries: Int) {
        if (entries !in JournalCapacity.CHOICES || current.shrink != null) return
        resizeJournal(entries, atMost = 0L)
    }

    /** The yes to [SettingsState.shrink]: the smaller size is applied, deleting at most the count the question
     * named (any number when it named none); a journal that would delete more by now is asked about again. */
    fun confirmShrink() {
        val ask = current.shrink ?: return
        mutable.update { it.copy(shrink = null) }
        resizeJournal(ask.entries, ask.removed)
    }

    /** Cancel, back, or a tap outside the question: the size stays. */
    fun cancelShrink() {
        mutable.update { it.copy(shrink = null) }
    }

    fun chooseTheme(mode: ThemeMode) {
        if (current.linkOpen) return
        scope.launch { seams.setThemeMode(mode) }
    }

    /** Sets [tag], empty for the system's; not while a link is open, nor the one in force, nor one not carried. */
    fun chooseLanguage(tag: String) {
        val now = current
        if (now.linkOpen || tag == now.language) return
        if (tag.isNotEmpty() && tag !in now.languages) return
        mutable.update { it.copy(language = tag) }
        scope.launch { seams.setAppLanguage(tag) }
    }

    fun chooseAutoLock(policy: AutoLockPolicy) {
        scope.launch { seams.setAutoLock(policy) }
    }

    fun chooseQrBacking(backing: QrBacking) {
        scope.launch { seams.setQrBacking(backing) }
    }

    /** A finger took the frame time's thumb. */
    fun frameDragStarted() {
        dragging = true
    }

    /** The thumb moved to [ms]: shown on its step, and written unless a finger is still on it. */
    fun frameMoved(ms: Long) {
        val snapped = QrFrameTime.snap(ms)
        mutable.update { it.copy(qrFrameMs = snapped) }
        if (!dragging) writeFrame(snapped)
    }

    /** The finger lifted: the value it left is written. Nothing without a drag. */
    fun frameReleased() {
        if (!dragging) return
        dragging = false
        writeFrame(current.qrFrameMs)
    }

    fun back() = seams.back()

    // One size at a time, the row held meanwhile; asked about when it would delete more than [atMost].
    private fun resizeJournal(entries: Int, atMost: Long?) {
        if (current.applyingSize) return
        mutable.update { it.copy(applyingSize = true) }
        scope.launch {
            try {
                val done = applyJournalSize(entries, atMost)
                if (done is JournalResize.Ask) mutable.update { it.copy(shrink = JournalShrink(entries, done.removed)) }
            } finally {
                mutable.update { it.copy(applyingSize = false) }
            }
        }
    }

    // Applied, then stored once the journal holds it, as one step the screen's going does not cut; null: not applied.
    private suspend fun applyJournalSize(entries: Int, atMost: Long?): JournalResize? = withContext(NonCancellable) {
        val done = try {
            seams.resizeJournal(entries, atMost)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return@withContext null
        }
        if (done == JournalResize.Done) seams.setJournalCapacity(entries)
        done
    }

    private fun writeFrame(ms: Long) {
        scope.launch { seams.setQrFrameMs(QrFrameTime.clamp(ms)) }
    }
}
