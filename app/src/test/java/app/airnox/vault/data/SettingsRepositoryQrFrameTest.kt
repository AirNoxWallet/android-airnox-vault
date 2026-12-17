package app.airnox.vault.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import app.airnox.vault.device.SessionParams
import app.airnox.vault.transport.QrBacking
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/** The two code settings as [DataStoreSettingsRepository] stores them, over an in-memory [DataStore]. The keys are
 * also read back raw, so an unclamped stored value cannot hide behind a reader that clamps it. */
class SettingsRepositoryQrFrameTest {

    /** A DataStore that keeps its one value in memory; `edit` goes through [updateData] as on disk. */
    private class MemoryDataStore(initial: Preferences = emptyPreferences()) : DataStore<Preferences> {
        val state = MutableStateFlow(initial)
        override val data: Flow<Preferences> = state
        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
            val next = transform(state.value)
            state.value = next
            return next
        }
    }

    private val frameKey = longPreferencesKey("qr_frame_ms")
    private val backingKey = stringPreferencesKey("qr_backing")

    private fun read(store: MemoryDataStore): Long =
        runBlocking { DataStoreSettingsRepository(store).qrFrameMs.first() }

    @Test
    fun `a phone that never chose reads the session's frame time`() {
        assertEquals(SessionParams.QR_TICK_MS, read(MemoryDataStore()))
        assertEquals(300L, read(MemoryDataStore()))
    }

    @Test
    fun `a stored frame time is read back`() {
        assertEquals(750L, read(MemoryDataStore(mutablePreferencesOf(frameKey to 750L))))
    }

    @Test
    fun `a stored value outside the range is read clamped`() {
        assertEquals(100L, read(MemoryDataStore(mutablePreferencesOf(frameKey to 0L))))
        assertEquals(2_000L, read(MemoryDataStore(mutablePreferencesOf(frameKey to 50_000L))))
    }

    @Test
    fun `a written frame time is stored clamped and read back`() {
        val store = MemoryDataStore()
        val repo = DataStoreSettingsRepository(store)
        runBlocking { repo.setQrFrameMs(500L) }
        assertEquals(500L, store.state.value[frameKey])
        assertEquals(500L, read(store))
        runBlocking { repo.setQrFrameMs(10L) }
        assertEquals(100L, store.state.value[frameKey])
        runBlocking { repo.setQrFrameMs(2_500L) }
        assertEquals(2_000L, store.state.value[frameKey])
        assertEquals(2_000L, read(store))
    }

    @Test
    fun `the backing is untouched by the frame time and still round-trips`() {
        val store = MemoryDataStore()
        val repo = DataStoreSettingsRepository(store)
        assertEquals(QrBacking.WHITE, runBlocking { repo.qrBacking.first() })
        runBlocking {
            repo.setQrFrameMs(800L)
            repo.setQrBacking(QrBacking.DIM)
        }
        assertEquals(QrBacking.DIM.name, store.state.value[backingKey])
        assertEquals(QrBacking.DIM, runBlocking { repo.qrBacking.first() })
        assertEquals(800L, read(store))
    }
}
