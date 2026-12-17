package app.airnox.vault.ui.components

import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.annotation.LayoutRes
import app.airnox.vault.R

/** Where a scaffold puts a child of its own (`app:layout_slot`). */
enum class ScaffoldSlot { BODY, FOOTER, ACTIONS, FAB, LIST }

/** A scaffold child's layout params: a [LinearLayout.LayoutParams] that also names its [slot]. */
class ScaffoldLayoutParams : LinearLayout.LayoutParams {
    var slot: ScaffoldSlot = ScaffoldSlot.BODY

    constructor(context: Context, attrs: AttributeSet?) : super(context, attrs) {
        val a = context.obtainStyledAttributes(attrs, R.styleable.ScaffoldSlot)
        try {
            slot = ScaffoldSlot.entries[a.getInt(R.styleable.ScaffoldSlot_layout_slot, ScaffoldSlot.BODY.ordinal)]
        } finally {
            a.recycle()
        }
    }

    constructor(width: Int, height: Int, slot: ScaffoldSlot = ScaffoldSlot.BODY) : super(width, height) {
        this.slot = slot
    }

    constructor(source: ViewGroup.LayoutParams) : super(source) {
        if (source is ScaffoldLayoutParams) slot = source.slot
    }
}

/** The frame both scaffolds share: it inflates its own parts from [frame], then routes every child a layout or a
 * caller adds into the container of its [ScaffoldSlot], in the order added. Main thread only. */
abstract class ScaffoldFrame(
    context: Context,
    attrs: AttributeSet?,
    defStyleRes: Int,
    @LayoutRes frame: Int,
) : LinearLayout(context, attrs, 0, defStyleRes) {

    private var framing = true
    private val styledStart = paddingStart
    private val styledEnd = paddingEnd
    private val styledTop = paddingTop
    private val styledBottom = paddingBottom

    init {
        LayoutInflater.from(context).inflate(frame, this, true)
        framing = false
    }

    private val titleRow = TitleRow(this)

    /** The container a child of [slot] goes into, or null when this scaffold has no such slot. */
    protected abstract fun containerFor(slot: ScaffoldSlot): ViewGroup?

    private var titleView: TextView = titleRow.title

    /** The header's one line, or the large title a frame shows in its place. */
    var title: CharSequence
        get() = titleView.text
        set(value) {
            titleView.text = value
        }

    /** Shows the title in [view] instead of the header row, where the step chip, help and the actions stay at the end. */
    protected fun showTitleIn(view: TextView) {
        view.text = title
        titleView = view
        titleRow.title.visibility = View.GONE
        titleRow.gap.visibility = View.VISIBLE
    }

    /** Whether the header row shows anything beside the title. */
    protected fun rowHoldsControls(): Boolean =
        listOf(titleRow.back, titleRow.step, titleRow.help).any { it.visibility == View.VISIBLE } ||
            titleRow.actions.childCount > 0

    /** Called after a control of the header row came or went. */
    protected open fun onRowChanged() = Unit

    /** Whether the back control shows on the title's row. */
    var showBack: Boolean
        get() = titleRow.back.visibility == View.VISIBLE
        set(value) {
            titleRow.back.visibility = if (value) View.VISIBLE else View.GONE
            onRowChanged()
        }

    /** What the back control does. */
    var onBack: (() -> Unit)? = null

    init {
        titleRow.back.setOnClickListener {
            val own = onBack
            if (own != null) {
                own()
            } else {
                (context.findActivity() as? OnBackPressedDispatcherOwner)?.onBackPressedDispatcher?.onBackPressed()
            }
        }
    }

    /** The screen's help topic: its help control shows on the title's row and opens it; null (the default) hides it. */
    var helpTopic: HelpTopic? = null
        set(value) {
            field = value
            titleRow.help.visibility = if (value != null) View.VISIBLE else View.GONE
            onRowChanged()
        }

    init {
        titleRow.help.setOnClickListener { view -> helpTopic?.let { HelpSheet.show(view, it) } }
    }

    /** Sets the step chip to "[index] / [total]"; a [total] of 0 hides it. */
    protected fun showStep(index: Int, total: Int) {
        val chip = titleRow.step
        if (total <= 0) {
            chip.visibility = View.GONE
        } else {
            chip.text = context.getString(R.string.components_step_chip, index, total)
            chip.visibility = View.VISIBLE
        }
        onRowChanged()
    }

    /** Pads the frame by window insets, given by physical side, on top of the padding its style gives it. */
    protected fun padBy(left: Int, top: Int, right: Int, bottom: Int) {
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        setPaddingRelative(
            styledStart + if (rtl) right else left,
            styledTop + top,
            styledEnd + if (rtl) left else right,
            styledBottom + bottom,
        )
    }

    override fun addView(child: View, index: Int, params: ViewGroup.LayoutParams) {
        if (framing) {
            super.addView(child, index, params)
            return
        }
        val slot = (params as? ScaffoldLayoutParams)?.slot ?: ScaffoldSlot.BODY
        val container = requireNotNull(containerFor(slot)) { "${javaClass.simpleName} has no $slot slot" }
        container.addView(child, linearParamsOf(params))
        container.visibility = View.VISIBLE
        onSlotFilled(slot)
        if (slot == ScaffoldSlot.ACTIONS) onRowChanged()
    }

    /** Called after a child went into [slot]'s container; the frame rearranges itself here if it needs to. */
    protected open fun onSlotFilled(slot: ScaffoldSlot) = Unit

    override fun generateLayoutParams(attrs: AttributeSet?): LinearLayout.LayoutParams =
        ScaffoldLayoutParams(context, attrs)

    override fun generateDefaultLayoutParams(): LinearLayout.LayoutParams =
        ScaffoldLayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)

    override fun generateLayoutParams(lp: ViewGroup.LayoutParams?): LinearLayout.LayoutParams =
        if (lp == null) generateDefaultLayoutParams() else ScaffoldLayoutParams(lp)

    override fun checkLayoutParams(p: ViewGroup.LayoutParams?): Boolean = p is ScaffoldLayoutParams

    // The containers are LinearLayouts: the params keep their weight, gravity and margins on the way in.
    private fun linearParamsOf(params: ViewGroup.LayoutParams): LinearLayout.LayoutParams = when (params) {
        is LinearLayout.LayoutParams -> LinearLayout.LayoutParams(params)
        is MarginLayoutParams -> LinearLayout.LayoutParams(params)
        else -> LinearLayout.LayoutParams(params)
    }

    /** The views of `part_title_row.xml`. */
    private class TitleRow(root: View) {
        val back: ImageButton = root.findViewById(R.id.top_bar_back)
        val title: TextView = root.findViewById(R.id.top_bar_title)
        val step: TextView = root.findViewById(R.id.top_bar_step)
        val help: ImageButton = root.findViewById(R.id.top_bar_help)
        val gap: View = root.findViewById(R.id.top_bar_title_gap)
        val actions: ViewGroup = root.findViewById(R.id.top_bar_actions)
    }
}
