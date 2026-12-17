package app.airnox.vault.ui.onboarding

import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The positions the backup check asks: one from each third of the phrase, so a backup that holds only part of it
 * (one column of the grid, the first half) fails the check. */
class ConfirmPositionsTest {

    private val thirds = mapOf(
        12 to listOf(0..3, 4..7, 8..11),
        15 to listOf(0..4, 5..9, 10..14),
        18 to listOf(0..5, 6..11, 12..17),
        21 to listOf(0..6, 7..13, 14..20),
        24 to listOf(0..7, 8..15, 16..23),
    )

    @Test
    fun `every draw asks one word from each third, in phrase order`() {
        thirds.forEach { (size, parts) ->
            val random = Random(size.toLong())
            repeat(DRAWS) {
                val drawn = ConfirmPositions.draw(size, random)
                assertEquals("$size words: $drawn asks three", 3, drawn.size)
                parts.forEachIndexed { k, third -> assertTrue("$size words: $drawn, ask $k in $third", drawn[k] in third) }
            }
        }
    }

    @Test
    fun `across many draws every position of the phrase is asked`() {
        thirds.keys.forEach { size ->
            val random = Random(size.toLong() * 7)
            val asked = (1..DRAWS).flatMap { ConfirmPositions.draw(size, random) }.toSet()
            assertEquals("$size words", (0 until size).toSet(), asked)
        }
    }

    @Test
    fun `a phrase shorter than three words asks each word it has`() {
        assertEquals(listOf(0, 1), ConfirmPositions.draw(2, Random(1)))
        assertEquals(emptyList<Int>(), ConfirmPositions.draw(0, Random(1)))
    }

    private companion object {
        /** Enough that a position never drawn is a fault, not luck: a third of 8 misses one with odds 0.875^1000. */
        const val DRAWS = 1000
    }
}
