package app.airnox.vault.ui.onboarding

import org.junit.Assert.assertEquals
import org.junit.Test

/** The order the recovery phrase is laid out in: down the first column, then down the next, as a paper backup card
 * numbers it. */
class PhraseGridTest {

    private fun numbers(count: Int, columns: Int = 2): List<List<Int?>> =
        PhraseGrid.rows(count, columns).map { row -> row.map { it?.plus(1) } }

    @Test
    fun `twelve words run one to six down the left and seven to twelve down the right`() {
        assertEquals(
            listOf(listOf(1, 7), listOf(2, 8), listOf(3, 9), listOf(4, 10), listOf(5, 11), listOf(6, 12)),
            numbers(12),
        )
    }

    @Test
    fun `twenty-four words put one to twelve on the left`() {
        val rows = numbers(24)
        assertEquals(12, rows.size)
        assertEquals((1..12).toList(), rows.map { it[0] })
        assertEquals((13..24).toList(), rows.map { it[1] })
    }

    @Test
    fun `an odd count fills the left column first and leaves the last right cell empty`() {
        val rows = numbers(15)
        assertEquals(8, rows.size)
        assertEquals((1..8).toList(), rows.map { it[0] })
        assertEquals((9..15).toList() + listOf(null), rows.map { it[1] })
    }

    @Test
    fun `every row has a cell for every column`() {
        listOf(1, 2, 3, 12, 15, 18, 21, 24).forEach { count ->
            listOf(1, 2, 3).forEach { columns ->
                val rows = PhraseGrid.rows(count, columns)
                assertEquals("$count words in $columns columns", (count + columns - 1) / columns, rows.size)
                rows.forEach { assertEquals(columns, it.size) }
                assertEquals(
                    "$count words in $columns columns: each word exactly once",
                    (0 until count).toList(),
                    rows.flatten().filterNotNull().sorted(),
                )
            }
        }
    }

    @Test
    fun `one column is the phrase in order`() {
        assertEquals((1..5).map { listOf(it) }, numbers(5, columns = 1))
    }

    @Test
    fun `seven words in three columns run down each column in turn`() {
        assertEquals(listOf(listOf(1, 4, 7), listOf(2, 5, null), listOf(3, 6, null)), numbers(7, columns = 3))
    }

    @Test
    fun `no words is no rows`() {
        assertEquals(emptyList<List<Int?>>(), PhraseGrid.rows(0, 2))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `a grid needs a column`() {
        PhraseGrid.rows(12, 0)
    }
}
