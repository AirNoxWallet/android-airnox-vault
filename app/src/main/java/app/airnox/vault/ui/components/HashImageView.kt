package app.airnox.vault.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.View
import androidx.annotation.VisibleForTesting
import app.airnox.vault.R
import app.airnox.vault.chain.HumanHashInput
import app.airnox.vault.chain.HumanHashPicture
import com.google.android.material.color.MaterialColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** An address's picture, rendered off the main thread, over the `app:picturePlate` when one is set. A null [input]
 * draws nothing, and a picture from a previous input never shows, not even for a frame. */
class HashImageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    /** A finished render, carrying the input it was rendered for. */
    internal class Rendered(val input: HumanHashInput.Canonical, val bitmap: Bitmap, val tag: String)

    private val sidePx = resources.getDimensionPixelSize(R.dimen.hash_side)
        .coerceIn(HumanHashPicture.MIN_SIZE_PX, HumanHashPicture.MAX_SIZE_PX)
    private val plate: Drawable?
    private val paint = Paint().apply { isFilterBitmap = false }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var rendering: Job? = null
    private var rendered: Rendered? = null

    /** The address's hh input, from [HumanHashInput.of] or [HumanHashInput.ofChainKey]; null for none. */
    var input: HumanHashInput.Canonical? = null
        set(value) {
            if (value == field) return
            field = value
            rendering?.cancel()
            rendering = null
            rendered = null
            contentDescription = null
            invalidate()
            if (isAttachedToWindow) render()
        }

    /** The tag of the picture shown, or null while none shows. */
    val shownTag: String? get() = rendered?.tag

    init {
        val a = context.obtainStyledAttributes(attrs, R.styleable.HashImageView)
        try {
            plate = a.getDrawable(R.styleable.HashImageView_picturePlate)
        } finally {
            a.recycle()
        }
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(resolveSize(sidePx, widthMeasureSpec), resolveSize(sidePx, heightMeasureSpec))
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (rendered == null) render()
    }

    override fun onDetachedFromWindow() {
        rendering?.cancel()
        rendering = null
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (isInEditMode) {
            paint.color = MaterialColors.getColor(this, R.attr.anxColorSurfaceAlt)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
            return
        }
        val shown = rendered?.bitmap ?: return
        val left = maxOf(0, (width - shown.width) / 2)
        val top = maxOf(0, (height - shown.height) / 2)
        plate?.run {
            setBounds(left, top, left + shown.width, top + shown.height)
            draw(canvas)
        }
        canvas.drawBitmap(shown, left.toFloat(), top.toFloat(), paint)
    }

    private fun render() {
        val wanted = input ?: return
        if (isInEditMode || rendering?.isActive == true) return
        rendering = scope.launch {
            val picture = HumanHashPicture.render(wanted, sidePx) ?: return@launch
            val bitmap = Bitmap.createBitmap(picture.argb(), picture.sizePx, picture.sizePx, Bitmap.Config.ARGB_8888)
            val done = Rendered(wanted, bitmap, picture.tag)
            post { show(done) }
        }
    }

    /** Shows [done] while it is still the input's and nothing shows yet; a render the input moved past is dropped. */
    @VisibleForTesting
    internal fun show(done: Rendered) {
        if (done.input != input || rendered != null) return
        rendered = done
        contentDescription = resources.getString(R.string.components_hash_picture, done.tag)
        invalidate()
    }
}
