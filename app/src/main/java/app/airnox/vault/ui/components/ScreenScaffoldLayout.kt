package app.airnox.vault.ui.components

import android.content.Context
import android.graphics.Rect
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.children
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.core.widget.NestedScrollView
import app.airnox.vault.R

/** The frame of a screen that offers NO way out (ScreenScaffold): one header row (back, the one-line title, the
 * step chip, the screen's actions), the scrolling body and an optional pinned footer. Main thread only. */
class ScreenScaffoldLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : ScaffoldFrame(context, attrs, R.style.Widget_AirNox_ScreenScaffold, R.layout.view_screen_scaffold) {

    private val body: ViewGroup = findViewById(R.id.scaffold_body)
    private val footer: ViewGroup = findViewById(R.id.scaffold_footer)
    private val actions: ViewGroup = findViewById(R.id.top_bar_actions)
    private val scroll: NestedScrollView = findViewById(R.id.scaffold_scroll)
    private val topRow: View = findViewById(R.id.scaffold_top_row)
    private val rowGap: View = findViewById(R.id.scaffold_row_gap)
    private val noRowGap: View = findViewById(R.id.scaffold_no_row_gap)
    private var leadView: TextView? = null
    private var captionView: TextView? = null
    private val centredChild: Int

    /** The sentence under a large title; none when empty. A frame without a large title has no lead. */
    var lead: CharSequence
        get() = leadView?.text ?: ""
        set(value) {
            val view = requireNotNull(leadView) { "a lead needs app:largeTitle" }
            view.text = value
            view.isVisible = value.isNotEmpty()
        }

    /** One centred line over the footer, saying what its button does; none when empty. */
    var footerCaption: CharSequence
        get() = captionView?.text ?: ""
        set(value) {
            if (value.isEmpty() && captionView == null) return
            val view = captionView ?: inflateCaption().also { captionView = it }
            view.text = value
            view.isVisible = value.isNotEmpty()
            footer.isVisible = footer.children.any { it.isVisible }
        }

    init {
        val a = context.obtainStyledAttributes(attrs, R.styleable.ScreenScaffoldLayout)
        try {
            if (a.getBoolean(R.styleable.ScreenScaffoldLayout_largeTitle, false)) {
                openWithTitle(
                    hero = a.getResourceId(R.styleable.ScreenScaffoldLayout_hero, 0),
                    tone = NoticeTone.entries.getOrNull(a.getInt(R.styleable.ScreenScaffoldLayout_heroTone, -1)),
                )
                lead = a.getText(R.styleable.ScreenScaffoldLayout_lead) ?: ""
            }
            footerCaption = a.getText(R.styleable.ScreenScaffoldLayout_footerCaption) ?: ""
            title = a.getText(R.styleable.ScreenScaffoldLayout_android_title) ?: ""
            showBack = a.getBoolean(R.styleable.ScreenScaffoldLayout_showBack, false)
            setStep(
                a.getInt(R.styleable.ScreenScaffoldLayout_stepIndex, 0),
                a.getInt(R.styleable.ScreenScaffoldLayout_stepTotal, 0),
            )
            centredChild = a.getResourceId(R.styleable.ScreenScaffoldLayout_centredChild, View.NO_ID)
        } finally {
            a.recycle()
        }
        // An animated scroll to the focused field would run on past the correction in onLayout and overshoot it.
        if (centredChild != View.NO_ID) scroll.isSmoothScrollingEnabled = false
        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            val status = insets.getInsets(WindowInsetsCompat.Type.statusBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            // The keyboard covers the navigation bar, so the bottom takes the larger of the two, not both.
            padBy(bars.left, status.top, bars.right, maxOf(bars.bottom, ime.bottom))
            WindowInsetsCompat.CONSUMED
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        val child = body.findViewById<View>(centredChild)?.takeIf { it.parent === body && it.isVisible } ?: return
        val lowered = body.paddingTop
        val top = centringTop(scroll.height, child.top - lowered + child.height / 2, body.height - lowered)
        if (top == lowered) return
        body.updatePadding(top = top)
        // The scroll is laid out again in place, so the body moves within this pass rather than on the next frame.
        val width = MeasureSpec.makeMeasureSpec(scroll.width, MeasureSpec.EXACTLY)
        scroll.measure(width, MeasureSpec.makeMeasureSpec(scroll.height, MeasureSpec.EXACTLY))
        scroll.layout(scroll.left, scroll.top, scroll.right, scroll.bottom)
        // The scroll to the focused field on a size change was measured against the old top: the child is brought
        // back into view whole, as when the keyboard opens over a body that no longer fits.
        if (child.hasFocus()) scroll.requestChildRectangleOnScreen(body, Rect(child.left, child.top, child.right, child.bottom), true)
    }

    // Before any child of the screen's own, so the block is the body's first. A [hero] with no [tone] is drawn as it is.
    private fun openWithTitle(@DrawableRes hero: Int, tone: NoticeTone?) {
        val block = LayoutInflater.from(context).inflate(R.layout.part_large_title, body, true)
        leadView = block.findViewById(R.id.large_title_lead)
        showTitleIn(block.findViewById(R.id.large_title))
        if (hero == 0) return
        val picture: ImageView = if (tone != null) {
            block.findViewById<IconTileView>(R.id.large_title_tile).also { it.tone = tone }
        } else {
            block.findViewById(R.id.large_title_logo)
        }
        picture.setImageResource(hero)
        picture.isVisible = true
    }

    private fun inflateCaption(): TextView =
        (LayoutInflater.from(context).inflate(R.layout.part_footer_caption, footer, false) as TextView)
            .also { footer.addView(it, 0) }

    override fun onRowChanged() {
        val shown = leadView == null || rowHoldsControls()
        topRow.isVisible = shown
        rowGap.isVisible = shown
        noRowGap.isVisible = !shown
    }

    /** Shows the step chip as "[index] / [total]"; a [total] of 0 hides it. */
    fun setStep(index: Int, total: Int) = showStep(index, total)

    override fun containerFor(slot: ScaffoldSlot): ViewGroup? = when (slot) {
        ScaffoldSlot.BODY -> body
        ScaffoldSlot.FOOTER -> footer
        ScaffoldSlot.ACTIONS -> actions
        ScaffoldSlot.FAB, ScaffoldSlot.LIST -> null
    }
}

/** How far to lower a body [content] px tall in a viewport [viewport] px tall so that the point [centre] px into
 * it sits at the viewport's centre: no further than leaves the whole body in view, and 0 when it does not fit at
 * all. */
internal fun centringTop(viewport: Int, centre: Int, content: Int): Int =
    minOf(maxOf(0, viewport / 2 - centre), maxOf(0, viewport - content))
