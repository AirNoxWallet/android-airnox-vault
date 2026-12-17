package app.airnox.vault.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/** The journal size as [DataStoreSettingsRepository] stores it, read back raw as well as through the repository. */
class SettingsRepositoryJournalSizeTest {
    private class MemoryDataStore(initial: Preferences = emptyPreferences()) : DataStore<Preferences> {
        val state = MutableStateFlow(initial)
        override val data: Flow<Preferences> = state
        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
            val next = transform(state.value)
            state.value = next
            return next
        }
    }

    private val key = intPreferencesKey("journal_capacity")

    @Test
    fun `a phone that never chose keeps 1024 and has nothing stored`() = runBlocking {
        val repo = DataStoreSettingsRepository(MemoryDataStore())
        assertEquals(1024, repo.journalCapacity.first())
        assertNull(repo.storedJournalCapacity())
    }

    @Test
    fun `a stored size is read back, raw and through the repository`() = runBlocking {
        val store = MemoryDataStore(mutablePreferencesOf(key to 4096))
        val repo = DataStoreSettingsRepository(store)
        assertEquals(4096, repo.journalCapacity.first())
        assertEquals(4096, repo.storedJournalCapacity())
        repo.setJournalCapacity(2048)
        assertEquals(2048, store.state.value[key])
        assertEquals(2048, repo.journalCapacity.first())
    }

    @Test
    fun `a size Settings does not offer is never stored`() {
        val store = MemoryDataStore(mutablePreferencesOf(key to 8192))
        val repo = DataStoreSettingsRepository(store)
        assertThrows(IllegalArgumentException::class.java) { runBlocking { repo.setJournalCapacity(1000) } }
        assertEquals(8192, store.state.value[key])
    }
}
