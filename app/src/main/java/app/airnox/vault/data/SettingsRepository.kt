package app.airnox.vault.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import app.airnox.vault.journal.JournalCapacity
import app.airnox.vault.transport.QrBacking
import app.airnox.vault.ui.theme.ThemeMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/** When the app auto-relocks after leaving the foreground. Evaluated against the device monotonic clock. */
enum class AutoLockPolicy(private val timeoutMs: Long?) {
    IMMEDIATELY(0L),
    AFTER_1_MIN(60_000L),
    AFTER_5_MIN(5 * 60_000L),
    MANUAL(null);

    /** True if a background gap of [elapsedMs] should relock under this policy. */
    fun shouldLock(elapsedMs: Long): Boolean = timeoutMs?.let { elapsedMs >= it } ?: false

    /** How long after leaving the foreground this policy relocks; null when it never does. */
    val lockAfterMs: Long? get() = timeoutMs
}

/** Durable app preferences (survive a full process restart, unlike the in-composition state). The real device
 * wallet/meta store is separate and JNI-backed; this is only for UI preferences. */
interface SettingsRepository {
    val themeMode: Flow<ThemeMode>
    val showHidden: Flow<Boolean>
    val autoLock: Flow<AutoLockPolicy>

    /** How bright the light field of a displayed QR symbol is painted. */
    val qrBacking: Flow<QrBacking>

    /** How long one frame of an animated code this phone shows stays on the screen, in ms ([QrFrameTime]): the
     * default is [QrFrameTime.DEFAULT_MS], a stored value is read clamped, and a written one is stored clamped. */
    val qrFrameMs: Flow<Long>

    /** How many entries the action journal keeps, one of [JournalCapacity.CHOICES]: [JournalCapacity.DEFAULT]
     * until one is stored, a stored value read through [JournalCapacity.fromStored]. */
    val journalCapacity: Flow<Int>
    suspend fun storedJournalCapacity(): Int?
    suspend fun setJournalCapacity(entries: Int)

    /** Whether the notification permission (Android 13+) has been asked for once already; it is never asked again. */
    val notificationsAsked: Flow<Boolean>
    suspend fun setNotificationsAsked()
    suspend fun setThemeMode(mode: ThemeMode)
    suspend fun setShowHidden(value: Boolean)
    suspend fun setAutoLock(policy: AutoLockPolicy)
    suspend fun setQrBacking(backing: QrBacking)
    suspend fun setQrFrameMs(ms: Long)
}

/** One DataStore instance per process, keyed off the (application) context. A corrupt/unreadable prefs file is
 * repaired in place (reset to empty = the first-launch defaults) on BOTH reads and writes, so recovery is
 * symmetric — no read-only half-measure. */
private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "settings",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

/** Build the repository from a context; call with the application context to avoid leaking an Activity. */
fun settingsRepository(context: Context): SettingsRepository =
    DataStoreSettingsRepository(context.applicationContext.settingsDataStore)

class DataStoreSettingsRepository(private val dataStore: DataStore<Preferences>) : SettingsRepository {
    private object Keys {
        val theme = stringPreferencesKey("theme_mode")
        val showHidden = booleanPreferencesKey("show_hidden")
        val autoLock = stringPreferencesKey("auto_lock")
        // There is no "biometric required" setting: the wallet key requires user authentication unconditionally.
        val qrBacking = stringPreferencesKey("qr_backing")
        val qrFrameMs = longPreferencesKey("qr_frame_ms")
        val notificationsAsked = booleanPreferencesKey("notifications_asked")
        val journalCapacity = intPreferencesKey("journal_capacity")
    }

    override val journalCapacity: Flow<Int> = dataStore.data.map { prefs ->
        JournalCapacity.fromStored(prefs[Keys.journalCapacity])
    }

    override suspend fun storedJournalCapacity(): Int? = dataStore.data.first()[Keys.journalCapacity]

    // Only a size Settings offers is stored: the journal deletes entries past what it reads back.
    override suspend fun setJournalCapacity(entries: Int) {
        require(entries in JournalCapacity.CHOICES) { "journal size $entries" }
        dataStore.edit { it[Keys.journalCapacity] = entries }
    }

    override val notificationsAsked: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[Keys.notificationsAsked] ?: false
    }

    override suspend fun setNotificationsAsked() {
        dataStore.edit { it[Keys.notificationsAsked] = true }
    }

    override val themeMode: Flow<ThemeMode> = dataStore.data.map { prefs ->
        // Absent (first launch) or an unrecognized stored value defaults to AUTO = follow the system.
        when (prefs[Keys.theme]) {
            ThemeMode.LIGHT.name -> ThemeMode.LIGHT
            ThemeMode.DARK.name -> ThemeMode.DARK
            else -> ThemeMode.AUTO
        }
    }

    override val showHidden: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[Keys.showHidden] ?: false
    }

    override val autoLock: Flow<AutoLockPolicy> = dataStore.data.map { prefs ->
        // Absent or unrecognized defaults to a sensible security default (relock after a minute).
        AutoLockPolicy.entries.firstOrNull { it.name == prefs[Keys.autoLock] } ?: AutoLockPolicy.AFTER_1_MIN
    }

    override val qrBacking: Flow<QrBacking> = dataStore.data.map { prefs ->
        // Absent (first launch) or an unrecognized stored value defaults to plain white.
        QrBacking.fromName(prefs[Keys.qrBacking])
    }

    override suspend fun setThemeMode(mode: ThemeMode) {
        dataStore.edit { it[Keys.theme] = mode.name }
    }

    override suspend fun setShowHidden(value: Boolean) {
        dataStore.edit { it[Keys.showHidden] = value }
    }

    override suspend fun setAutoLock(policy: AutoLockPolicy) {
        dataStore.edit { it[Keys.autoLock] = policy.name }
    }

    override suspend fun setQrBacking(backing: QrBacking) {
        dataStore.edit { it[Keys.qrBacking] = backing.name }
    }

    override val qrFrameMs: Flow<Long> = dataStore.data.map { prefs ->
        // Absent (first launch, or a phone that predates the setting) is the session's frame time; a stored
        // value is clamped on the way out too, so a damaged file cannot hand the tick loop a 0.
        QrFrameTime.fromStored(prefs[Keys.qrFrameMs])
    }

    override suspend fun setQrFrameMs(ms: Long) {
        dataStore.edit { it[Keys.qrFrameMs] = QrFrameTime.clamp(ms) }
    }
}
