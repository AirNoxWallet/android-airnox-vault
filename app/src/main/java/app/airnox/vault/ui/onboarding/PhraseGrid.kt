package app.airnox.vault.ui.onboarding

/** The order the recovery phrase is laid out in, as [WordGridView] draws it: down the first column, then down the
 * next, as a paper backup card numbers it. */
object PhraseGrid {
    /** Takes the phrase's word [count] and the grid's [columns]; returns one list per row, each with [columns]
     * cells holding a word's 0-based position, or null for a cell past the phrase's end. */
    fun rows(count: Int, columns: Int): List<List<Int?>> {
        require(columns > 0) { "a grid needs at least one column" }
        val rowCount = (count + columns - 1) / columns
        return List(rowCount) { row -> List(columns) { column -> (column * rowCount + row).takeIf { it < count } } }
    }
}
