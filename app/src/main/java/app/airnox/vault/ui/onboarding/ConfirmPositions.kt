package app.airnox.vault.ui.onboarding

import java.security.SecureRandom
import java.util.Random

/** The positions the backup check asks for: one word from each third of the phrase, so a backup that holds only
 * part of it (one column of the grid, the first half) fails the check rather than passing it. */
object ConfirmPositions {
    /** Takes the phrase's word [size] and the [random] source; returns one 0-based position from each third
     * `[size*k/3, size*(k+1)/3)`, in phrase order, so distinct. */
    fun draw(size: Int, random: Random = SecureRandom()): List<Int> = (0 until THIRDS).mapNotNull { k ->
        val from = size * k / THIRDS
        val until = size * (k + 1) / THIRDS
        if (from < until) from + random.nextInt(until - from) else null
    }

    private const val THIRDS = 3
}
