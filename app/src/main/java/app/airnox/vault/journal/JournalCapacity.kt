package app.airnox.vault.journal

/** How many entries the journal keeps at least: one of [CHOICES], [DEFAULT] until the person picks another. */
object JournalCapacity {
    const val DEFAULT = ActionJournal.DEFAULT_CAPACITY

    /** The sizes Settings offers, smallest first. */
    val CHOICES = listOf(DEFAULT, 2048, 4096, 8192)

    /** The size a stored value stands for: [DEFAULT] when none is stored, else the largest choice not above it, so
     * a size this build does not offer is never read as a smaller one than the next choice down. */
    fun fromStored(stored: Int?): Int = stored?.let { s -> CHOICES.lastOrNull { it <= s } } ?: DEFAULT

    /** The smallest choice that keeps everything a journal holds, [keepsAllFrom] being the smallest capacity that
     * deletes nothing of it; that capacity itself when no choice is that large. */
    fun holding(keepsAllFrom: Long): Int =
        CHOICES.firstOrNull { it >= keepsAllFrom } ?: keepsAllFrom.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
}
