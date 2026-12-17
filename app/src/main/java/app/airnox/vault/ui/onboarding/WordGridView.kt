package app.airnox.vault.ui.onboarding

import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import app.airnox.vault.R
import app.airnox.vault.text.ProtocolText

/** The recovery phrase as a grid (WordGrid): [columns] cells a row, each the word's number and the word, numbered
 * down each column in turn ([PhraseGrid]), word 1 top left in every locale because the order is the phrase's. Main
 * thread only. */
class WordGridView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs, 0, R.style.Widget_AirNox_WordGrid) {

    /** Cells a row. */
    var columns: Int = DEFAULT_COLUMNS
        set(value) {
            require(value > 0) { "a grid needs at least one column" }
            field = value
            rebuild()
        }

    /** The words shown, in order. */
    var words: List<String> = emptyList()
        set(value) {
            field = value
            rebuild()
        }

    init {
        val a = context.obtainStyledAttributes(attrs, R.styleable.WordGridView)
        try {
            columns = a.getInt(R.styleable.WordGridView_wordColumns, DEFAULT_COLUMNS)
            words = a.getTextArray(R.styleable.WordGridView_android_entries)?.map { it.toString() }.orEmpty()
        } finally {
            a.recycle()
        }
    }

    private fun rebuild() {
        removeAllViews()
        val inflater = LayoutInflater.from(context)
        val inOrder = arrayOfNulls<View>(words.size)
        PhraseGrid.rows(words.size, columns).forEach { cells ->
            val row = inflater.inflate(R.layout.part_word_row, this, false) as LinearLayout
            cells.forEach { index ->
                val cell = inflater.inflate(R.layout.item_word_cell, row, false)
                if (index == null) {
                    // Holds its place in the row and is no stop: the cell's layout makes every word one.
                    cell.visibility = View.INVISIBLE
                    cell.isScreenReaderFocusable = false
                } else {
                    // A position in the phrase: ASCII digits in an isolate, as every protocol value.
                    cell.findViewById<TextView>(R.id.word_number).text = ProtocolText.of(index + 1)
                    cell.findViewById<TextView>(R.id.word_text).text = words[index]
                    cell.id = View.generateViewId()
                    inOrder[index] = cell
                }
                row.addView(cell)
            }
            addView(row)
        }
        // Each word after the one before it in the phrase, not after its neighbour in the row.
        inOrder.filterNotNull().zipWithNext { before, cell -> cell.accessibilityTraversalAfter = before.id }
    }

    private companion object {
        const val DEFAULT_COLUMNS = 2
    }
}
