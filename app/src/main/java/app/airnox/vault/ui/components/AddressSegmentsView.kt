package app.airnox.vault.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.style.TtsSpan
import android.util.AttributeSet
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import androidx.annotation.VisibleForTesting
import app.airnox.vault.R
import app.airnox.vault.text.RequestText
import app.airnox.vault.ui.theme.atWeight
import com.google.android.material.textview.MaterialTextView
import kotlin.math.ceil

/** An address in groups of four on as many lines as it needs. The view draws the cells itself and grows with the
 * address, so no line is ever cut or ellipsized. */
class AddressSegmentsView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : MaterialTextView(context, attrs, R.attr.anxAddressSegmentsStyle) {

    private val groupGapPx: Int
    private val lineGapPx: Int
    private val escapeColor: Int
    private val prefixColor: Int
    private val highlightColor: Int
    private val highlightWeight: Int
    private val highlightPaint = TextPaint()
    private var cells: List<AddressCell> = emptyList()
    private var groups: List<String> = emptyList()
    private var cellPx = 0

    /** The groups on each line, as last measured: what [onDraw] draws. */
    @VisibleForTesting
    var lines: List<List<String>> = emptyList()
        private set

    /** The address shown; the empty string shows nothing. */
    var address: String = ""
        set(value) {
            if (value == field) return
            field = value
            cells = addressCells(value)
            groups = cells.map { it.text }
            // Never the raw string: the node text, the assist structure and content capture read `text`, and a
            // service that copies any text on screen would carry a bidi or zero-width character past the copy rule.
            text = RequestText.shown(value)
            contentDescription = spoken(value)
            armCopy()
            requestLayout()
            invalidate()
        }

    /** Whether a tap copies the address too, where a tap always did; a long press copies either way. */
    var copyOnTap: Boolean = false
        set(value) {
            field = value
            armCopy()
        }

    init {
        val a = context.obtainStyledAttributes(attrs, R.styleable.AddressSegmentsView, R.attr.anxAddressSegmentsStyle, 0)
        try {
            groupGapPx = a.getDimensionPixelSize(R.styleable.AddressSegmentsView_groupGap, 0)
            lineGapPx = a.getDimensionPixelSize(R.styleable.AddressSegmentsView_lineGap, 0)
            escapeColor = a.getColor(R.styleable.AddressSegmentsView_escapeColor, currentTextColor)
            prefixColor = a.getColor(R.styleable.AddressSegmentsView_prefixColor, currentTextColor)
            highlightColor = a.getColor(R.styleable.AddressSegmentsView_highlightColor, currentTextColor)
            highlightWeight = a.getInt(R.styleable.AddressSegmentsView_highlightWeight, 0)
        } finally {
            a.recycle()
        }
        // The groups are protocol order, never mirrored: an Arabic screen shows them as an English one does.
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        textDirection = View.TEXT_DIRECTION_LTR
        setOnLongClickListener { copy() }
        armCopy()
        // The layout editor's preview: `tools:text` arrives as the text.
        if (isInEditMode) address = text.toString()
    }

    /** Copies the address as it arrived, unless it holds a character no address has; whether it copied. */
    private fun copy(): Boolean {
        if (hasForeignCharacters(address)) return false
        context.getSystemService(ClipboardManager::class.java)
            ?.setPrimaryClip(ClipData.newPlainText(null, addressClip(address)))
        return true
    }

    /** Arms the gestures that copy, and names each for a screen reader (a tappable address is heard as a button);
     * an address with a character no address has offers none. */
    private fun armCopy() {
        val copies = !hasForeignCharacters(address)
        val tap = copyOnTap && copies
        setOnClickListener(if (tap) OnClickListener { copy() } else null)
        isClickable = tap
        isLongClickable = copies
        val press = AccessibilityNodeInfo.ACTION_LONG_CLICK
        accessibilityDelegate = when {
            !copies -> null
            tap -> ClickLabel(Button::class.java.name, listOf(AccessibilityNodeInfo.ACTION_CLICK, press)) {
                copyLabel()
            }
            else -> ClickLabel(actions = listOf(press)) { copyLabel() }
        }
    }

    private fun copyLabel(): CharSequence = context.getString(R.string.components_copy_address)

    /** The left edge of the group at [index] and the top of its line, in this view's pixels. */
    @VisibleForTesting
    internal fun cellOrigin(index: Int): Pair<Int, Int> {
        val perLine = lines.firstOrNull()?.size ?: 1
        return cellOrigin(index / perLine, index % perLine)
    }

    private fun cellOrigin(line: Int, column: Int): Pair<Int, Int> =
        paddingLeft + cellLeft(column, cellPx, groupGapPx) to paddingTop + line * (lineHeight + lineGapPx)

    /** The width the cell at [index] is drawn in, its runs side by side, each in its own paint. */
    @VisibleForTesting
    internal fun cellWidth(index: Int): Int =
        ceil(cells[index].runs.sumOf { paintOf(it.ink).measureText(it.text).toDouble() }).toInt()

    // The highlight's paint: the text's own (its size, face and figure features) at the highlight's weight. Read again
    // at every measure, so it follows a text appearance set after the view was made.
    private fun refreshHighlightPaint() {
        highlightPaint.set(paint)
        if (highlightWeight > 0) highlightPaint.typeface = paint.typeface.atWeight(highlightWeight)
    }

    private fun paintOf(ink: AddressInk): TextPaint = if (ink == AddressInk.HIGHLIGHT) highlightPaint else paint

    private fun colorOf(ink: AddressInk): Int = when (ink) {
        AddressInk.ESCAPE -> escapeColor
        AddressInk.PREFIX -> prefixColor
        AddressInk.HIGHLIGHT -> highlightColor
        AddressInk.PLAIN -> currentTextColor
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        refreshHighlightPaint()
        cellPx = cells.indices.maxOfOrNull { cellWidth(it) } ?: 0
        val widest = ADDRESS_GROUPS_PER_LINE * cellPx + (ADDRESS_GROUPS_PER_LINE - 1) * groupGapPx
        val width = resolveSize(widest + paddingLeft + paddingRight, widthMeasureSpec)
        lines = addressLines(groups, groupsPerLine(width - paddingLeft - paddingRight, cellPx, groupGapPx))
        val content = if (lines.isEmpty()) 0 else lines.size * lineHeight + (lines.size - 1) * lineGapPx
        // The height is never limited: a block that grows is the contract, so the spec's ceiling is not applied.
        setMeasuredDimension(width, content + paddingTop + paddingBottom)
    }

    override fun onDraw(canvas: Canvas) {
        paint.drawableState = drawableState
        highlightPaint.drawableState = drawableState
        val metrics = paint.fontMetricsInt
        val inset = (lineHeight - (metrics.descent - metrics.ascent)) / 2 - metrics.ascent
        val perLine = lines.firstOrNull()?.size ?: 1
        lines.forEachIndexed { line, shown ->
            shown.indices.forEach { column ->
                val (left, top) = cellOrigin(line, column)
                var x = left.toFloat()
                cells[line * perLine + column].runs.forEach { run ->
                    val runPaint = paintOf(run.ink)
                    runPaint.color = colorOf(run.ink)
                    canvas.drawText(run.text, x, (top + inset).toFloat(), runPaint)
                    x += runPaint.measureText(run.text)
                }
            }
        }
    }

    /** [spokenGroups] with each cell spelled out, so an engine reads "Fe" or "dead" letter by letter; first, for
     * an address that holds a character no address has, the warning that its escapes are not part of it. */
    private fun spoken(value: String): CharSequence {
        val out = SpannableStringBuilder()
        val warned = hasForeignCharacters(value)
        if (warned) out.append(context.getString(R.string.components_address_foreign_characters))
        addressGroups(value).forEachIndexed { i, group ->
            if (i > 0 || warned) out.append(SPOKEN_SEPARATOR)
            val start = out.length
            out.append(group)
            out.setSpan(TtsSpan.VerbatimBuilder(group).build(), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return out
    }
}
