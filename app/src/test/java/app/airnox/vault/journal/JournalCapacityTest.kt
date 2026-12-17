package app.airnox.vault.journal

import org.junit.Assert.assertEquals
import org.junit.Test

/** The journal sizes Settings offers, and what a stored value is read as. */
class JournalCapacityTest {
    @Test
    fun `the choices are the four sizes, the default first`() {
        assertEquals(listOf(1024, 2048, 4096, 8192), JournalCapacity.CHOICES)
        assertEquals(ActionJournal.DEFAULT_CAPACITY, JournalCapacity.DEFAULT)
    }

    @Test
    fun `nothing stored is the default, a stored choice is itself`() {
        assertEquals(1024, JournalCapacity.fromStored(null))
        JournalCapacity.CHOICES.forEach { assertEquals(it, JournalCapacity.fromStored(it)) }
    }

    @Test
    fun `a value off the list reads as the largest choice not above it, never below the default`() {
        assertEquals(1024, JournalCapacity.fromStored(2047))
        assertEquals(2048, JournalCapacity.fromStored(2049))
        assertEquals(4096, JournalCapacity.fromStored(8191))
        assertEquals(8192, JournalCapacity.fromStored(16_384))
        assertEquals(1024, JournalCapacity.fromStored(1023))
        assertEquals(1024, JournalCapacity.fromStored(0))
        assertEquals(1024, JournalCapacity.fromStored(-1))
    }

    @Test
    fun `the choice holding a journal is the smallest that deletes none of it`() {
        assertEquals(1024, JournalCapacity.holding(0))
        assertEquals(1024, JournalCapacity.holding(1024))
        assertEquals(2048, JournalCapacity.holding(1025))
        assertEquals(8192, JournalCapacity.holding(8192))
        assertEquals("past every choice, the capacity itself", 8193, JournalCapacity.holding(8193))
    }
}
