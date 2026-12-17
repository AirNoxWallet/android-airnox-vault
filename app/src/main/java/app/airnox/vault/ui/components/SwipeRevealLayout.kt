package app.airnox.vault.ui.components

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import androidx.core.content.res.ResourcesCompat
import androidx.customview.widget.ViewDragHelper
import app.airnox.vault.R
import kotlin.math.abs

/** A row whose content slides aside to reveal actions under it (the wallet card's Rename and Delete, a peer's
 * Delete): two children, the actions first and the content second. A tap on an open row shuts it and never reaches
 * the content. Main thread only. */
class SwipeRevealLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {

    /** Where the actions sit on the line. */
    enum class Edge { START, END }

    var revealEdge: Edge
    var revealDistance: Int

    /** Called with the new state each time the row comes to rest open or shut. */
    var onRevealChanged: ((open: Boolean) -> Unit)? = null

    /** Whether the row last came to rest open. */
    var isOpen: Boolean = false
        private set

    private val openShare = ResourcesCompat.getFloat(resources, R.dimen.swipe_open_share)
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val drag: ViewDragHelper = ViewDragHelper.create(this, Dragging())
    private var shift = 0
    private var downX = 0f
    private var downY = 0f
    private var tapToShut = false

    init {
        val a = context.obtainStyledAttributes(attrs, R.styleable.SwipeRevealLayout)
        try {
            revealEdge = Edge.entries[a.getInt(R.styleable.SwipeRevealLayout_revealEdge, Edge.END.ordinal)]
            revealDistance = a.getDimensionPixelSize(
                R.styleable.SwipeRevealLayout_revealDistance,
                resources.getDimensionPixelSize(R.dimen.swipe_reveal),
            )
        } finally {
            a.recycle()
        }
    }

    private val actions: View get() = getChildAt(0)
    private val content: View get() = getChildAt(1)

    // The content's shift when open, in physical pixels: away from the actions' edge.
    private val openShift: Int
        get() {
            val actionsOnTheRight = (revealEdge == Edge.END) == (layoutDirection == LAYOUT_DIRECTION_LTR)
            return if (actionsOnTheRight) -revealDistance else revealDistance
        }

    private val restLeft: Int get() = paddingLeft

    /** Slides the row open, animated when [animate] and the row is laid out. */
    fun open(animate: Boolean = true) = moveTo(openShift, animate)

    /** Slides the row shut, animated when [animate] and the row is laid out. */
    fun shut(animate: Boolean = true) = moveTo(0, animate)

    override fun onViewAdded(child: View) {
        super.onViewAdded(child)
        check(childCount <= 2) { "a SwipeRevealLayout holds the actions and the content, nothing else" }
        if (childCount == 2) actions.visibility = if (shift == 0) INVISIBLE else VISIBLE
    }

    // The row is the content's size: the actions take the content's height, never the other way round.
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (childCount < 2) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            return
        }
        measureChildWithMargins(content, widthMeasureSpec, 0, heightMeasureSpec, 0)
        val margins = content.layoutParams as MarginLayoutParams
        setMeasuredDimension(
            resolveSize(content.measuredWidth + margins.leftMargin + margins.rightMargin + paddingLeft + paddingRight, widthMeasureSpec),
            resolveSize(content.measuredHeight + margins.topMargin + margins.bottomMargin + paddingTop + paddingBottom, heightMeasureSpec),
        )
        actions.measure(
            MeasureSpec.makeMeasureSpec(revealDistance, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(content.measuredHeight, MeasureSpec.EXACTLY),
        )
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (childCount < 2) return
        val actionsLeft = if (openShift < 0) width - paddingRight - revealDistance else paddingLeft
        actions.layout(actionsLeft, content.top, actionsLeft + revealDistance, content.bottom)
        content.offsetLeftAndRight(shift)
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (childCount < 2) return false
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            downX = ev.x
            downY = ev.y
            tapToShut = isOpen && isUnder(content, ev)
        }
        val dragging = drag.shouldInterceptTouchEvent(ev)
        return dragging || tapToShut
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (childCount < 2) return super.onTouchEvent(ev)
        drag.processTouchEvent(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_UP -> {
                val still = abs(ev.x - downX) < touchSlop && abs(ev.y - downY) < touchSlop
                if (tapToShut && still) shut()
                tapToShut = false
            }
            MotionEvent.ACTION_CANCEL -> tapToShut = false
        }
        return true
    }

    override fun computeScroll() {
        if (drag.continueSettling(true)) postInvalidateOnAnimation()
    }

    private fun moveTo(target: Int, animate: Boolean) {
        if (childCount < 2) return
        if (animate && isLaidOut && drag.smoothSlideViewTo(content, restLeft + target, content.top)) {
            actions.visibility = VISIBLE
            postInvalidateOnAnimation()
            return
        }
        drag.abort()
        content.offsetLeftAndRight(target - shift)
        shift = target
        holdFace()
        settled()
    }

    // The content's scroll undoes its slide, so what it draws stays put while its edge moves over it.
    private fun holdFace() = content.scrollTo(shift, 0)

    // The row came to rest: the actions show only while it is open, and the listener hears of a change.
    private fun settled() {
        actions.visibility = if (shift == 0) INVISIBLE else VISIBLE
        val nowOpen = shift != 0
        if (nowOpen == isOpen) return
        isOpen = nowOpen
        onRevealChanged?.invoke(nowOpen)
    }

    private fun isUnder(view: View, ev: MotionEvent): Boolean =
        ev.x >= view.left && ev.x < view.right && ev.y >= view.top && ev.y < view.bottom

    private inner class Dragging : ViewDragHelper.Callback() {
        override fun tryCaptureView(child: View, pointerId: Int): Boolean =
            childCount == 2 && child === content && revealDistance > 0

        override fun clampViewPositionHorizontal(child: View, left: Int, dx: Int): Int =
            left.coerceIn(restLeft + minOf(0, openShift), restLeft + maxOf(0, openShift))

        override fun clampViewPositionVertical(child: View, top: Int, dy: Int): Int = child.top

        override fun getViewHorizontalDragRange(child: View): Int = revealDistance

        override fun onViewCaptured(capturedChild: View, activePointerId: Int) {
            parent?.requestDisallowInterceptTouchEvent(true)
        }

        override fun onViewPositionChanged(changedView: View, left: Int, top: Int, dx: Int, dy: Int) {
            shift = left - restLeft
            holdFace()
            if (shift != 0) actions.visibility = VISIBLE
        }

        override fun onViewReleased(releasedChild: View, xvel: Float, yvel: Float) {
            val open = settlesOpen(shift, openShift, xvel, revealDistance.toFloat(), openShare)
            drag.settleCapturedViewAt(restLeft + if (open) openShift else 0, releasedChild.top)
            postInvalidateOnAnimation()
        }

        override fun onViewDragStateChanged(state: Int) {
            if (state == ViewDragHelper.STATE_IDLE) settled()
        }
    }
}

/** Whether a row released at [shift] settles open, its open shift being [openShift] (both in physical pixels): a
 * fling toward open or toward shut faster than [flingVelocity] px/s decides; otherwise it is open past [openShare]
 * of the way. */
internal fun settlesOpen(shift: Int, openShift: Int, velocity: Float, flingVelocity: Float, openShare: Float): Boolean {
    if (openShift == 0) return false
    val towardOpen = if (openShift > 0) velocity else -velocity
    return when {
        towardOpen > flingVelocity -> true
        towardOpen < -flingVelocity -> false
        else -> abs(shift) > abs(openShift) * openShare
    }
}
