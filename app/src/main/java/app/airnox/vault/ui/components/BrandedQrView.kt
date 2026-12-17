package app.airnox.vault.ui.components

import android.content.Context
import android.content.res.TypedArray
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import app.airnox.vault.R
import app.airnox.vault.qr.BrandedQr
import app.airnox.vault.qr.NativeQrModuleSource
import app.airnox.vault.transport.QrBacking
import kotlin.math.min

/** The branded QR symbol as a widget. A screen that shows a secret here sets FLAG_SECURE and calls [clear] when it
 * goes; the view wipes its bitmap whenever it replaces it or leaves the window. */
class BrandedQrView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = R.attr.anxBrandedQrStyle,
    defStyleRes: Int = R.style.Widget_AirNox_BrandedQr,
) : View(context, attrs, defStyleAttr, defStyleRes) {

    private val theme: BrandedQr.Theme
    private val logoBitmap: Bitmap?
    private val cornerRadius: Float
    private var shownLevel: BrandedQr.Level
    private val qr: BrandedQr?

    private var bitmap: Bitmap? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val placeholderPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val card = RectF()
    private val markBounds = RectF()
    private val shift = Matrix()

    init {
        val a = context.obtainStyledAttributes(attrs, R.styleable.BrandedQrView, defStyleAttr, defStyleRes)
        try {
            theme = BrandedQr.Theme(
                ink = requiredColor(a, R.styleable.BrandedQrView_qrInk, "qrInk"),
                normal = requiredColor(a, R.styleable.BrandedQrView_qrFieldNormal, "qrFieldNormal"),
                soft = requiredColor(a, R.styleable.BrandedQrView_qrFieldSoft, "qrFieldSoft"),
                dim = requiredColor(a, R.styleable.BrandedQrView_qrFieldDim, "qrFieldDim"),
            )
            val logoId = a.getResourceId(R.styleable.BrandedQrView_qrLogo, 0)
            // Decoded at its own size: the renderer box-filters it to the cell it gets, once per bitmap.
            logoBitmap = if (logoId == 0) {
                null
            } else {
                BitmapFactory.decodeResource(resources, logoId, BitmapFactory.Options().apply { inScaled = false })
            }
            cornerRadius = a.getDimension(R.styleable.BrandedQrView_qrCornerRadius, 0f)
            shownLevel = BrandedQr.Level.entries[a.getInt(R.styleable.BrandedQrView_qrLevel, 0)]
        } finally {
            a.recycle()
        }
        qr = if (isInEditMode) {
            null
        } else {
            BrandedQr(theme, logoBitmap?.let(::toLogo), BrandedQr.Style(), NativeQrModuleSource)
        }
        qr?.level = shownLevel
        paint.isFilterBitmap = false
    }

    /** The light field drawn; switching it repaints. */
    var level: BrandedQr.Level
        get() = shownLevel
        set(value) {
            if (value == shownLevel) return
            shownLevel = value
            qr?.level = value
            dropBitmap()
            invalidate()
        }

    /** The symbol version shown, 1..40; 0 when empty. */
    val version: Int get() = qr?.version ?: 0

    /** The symbol side in modules without the quiet zone; 0 when empty. */
    val symbolModules: Int get() = qr?.symbolModules ?: 0

    /** The side of the square cleared for the logo, in modules; 0 when the symbol carries none. */
    val logoModules: Int get() = qr?.logoModules ?: 0

    /** Shows [text] (an address, a payment URI). @throws IllegalArgumentException over capacity; the symbol stays. */
    fun setText(text: String) {
        qr?.setText(text)
        dropBitmap()
        invalidate()
    }

    /** Shows the secret in [payload], which the caller owns and wipes; see the class note on FLAG_SECURE. */
    fun setSecret(payload: ByteArray) {
        qr?.setSecret(payload)
        dropBitmap()
        invalidate()
    }

    /** Drops the symbol and its bitmap, wiping both. */
    fun clear() {
        qr?.clear()
        dropBitmap()
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // Square: the side the parent allows on the tighter axis, and the suggested minimum when it allows anything.
        val widthLimit = limit(widthMeasureSpec)
        val heightLimit = limit(heightMeasureSpec)
        val side = when {
            widthLimit != null && heightLimit != null -> min(widthLimit, heightLimit)
            else -> widthLimit ?: heightLimit ?: suggestedMinimumWidth
        }
        setMeasuredDimension(resolveSize(side, widthMeasureSpec), resolveSize(side, heightMeasureSpec))
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        dropBitmap()
    }

    override fun onDetachedFromWindow() {
        dropBitmap()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val innerWidth = width - paddingLeft - paddingRight
        val innerHeight = height - paddingTop - paddingBottom
        val available = min(innerWidth, innerHeight)
        if (available <= 0) return
        val symbol = qr
        if (symbol == null) {
            drawPlaceholder(canvas, available)
            return
        }
        val shown = bitmap ?: render(symbol, available) ?: return
        val left = paddingLeft + (innerWidth - shown.width) / 2
        val top = paddingTop + (innerHeight - shown.height) / 2
        card.set(left.toFloat(), top.toFloat(), (left + shown.width).toFloat(), (top + shown.height).toFloat())
        // Whole-pixel offset and no filtering: each module keeps exactly the pixels the renderer gave it.
        shift.setTranslate(left.toFloat(), top.toFloat())
        paint.shader?.setLocalMatrix(shift)
        val quiet = (symbol.sideModules - symbol.symbolModules) / 2f * shown.width / symbol.sideModules
        val radius = min(cornerRadius, CORNER_QUIET_ZONES * quiet)
        canvas.drawRoundRect(card, radius, radius, paint)
    }

    private fun render(symbol: BrandedQr, available: Int): Bitmap? {
        val pixels = symbol.render(available) ?: return null
        try {
            val made = Bitmap.createBitmap(pixels.side, pixels.side, Bitmap.Config.ARGB_8888)
            made.setPixels(pixels.argb, 0, pixels.side, 0, 0, pixels.side, pixels.side)
            bitmap = made
            paint.shader = BitmapShader(made, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            return made
        } finally {
            pixels.wipe()
        }
    }

    // A bitmap that showed a secret is overwritten before it is released: recycle() frees, it does not clear.
    private fun dropBitmap() {
        paint.shader = null
        bitmap?.let {
            it.eraseColor(Color.TRANSPARENT)
            it.recycle()
        }
        bitmap = null
    }

    // The layout editor's stand-in: the field and the logo, no symbol, no native code.
    private fun drawPlaceholder(canvas: Canvas, available: Int) {
        val left = paddingLeft + (width - paddingLeft - paddingRight - available) / 2f
        val top = paddingTop + (height - paddingTop - paddingBottom - available) / 2f
        card.set(left, top, left + available, top + available)
        placeholderPaint.color = theme.normal
        canvas.drawRoundRect(card, cornerRadius, cornerRadius, placeholderPaint)
        val mark = logoBitmap ?: return
        val side = available * BrandedQr.Style().logoShare.toFloat()
        val inset = (available - side) / 2f
        markBounds.set(left + inset, top + inset, left + inset + side, top + inset + side)
        canvas.drawBitmap(mark, null, markBounds, placeholderPaint)
    }

    private fun toLogo(bitmap: Bitmap): BrandedQr.Logo {
        val argb = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(argb, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return BrandedQr.Logo(bitmap.width, bitmap.height, argb)
    }

    private companion object {
        // The corner may round at most this many quiet-zone widths: a circle of radius r leaves a point q in from both
        // edges alone while r <= 3.41 q.
        const val CORNER_QUIET_ZONES = 3f

        fun limit(spec: Int): Int? =
            if (MeasureSpec.getMode(spec) == MeasureSpec.UNSPECIFIED) null else MeasureSpec.getSize(spec)

        fun requiredColor(a: TypedArray, index: Int, name: String): Int {
            require(a.hasValue(index)) { "BrandedQrView needs $name from its style (Widget.AirNox.BrandedQr)" }
            return a.getColor(index, 0)
        }
    }
}

/** The branded field for each step of the brightness row: the same three steps, in the desktop's colours. */
fun brandedLevelOf(backing: QrBacking): BrandedQr.Level = when (backing) {
    QrBacking.WHITE -> BrandedQr.Level.NORMAL
    QrBacking.SOFT -> BrandedQr.Level.SOFT
    QrBacking.DIM -> BrandedQr.Level.DIM
}
