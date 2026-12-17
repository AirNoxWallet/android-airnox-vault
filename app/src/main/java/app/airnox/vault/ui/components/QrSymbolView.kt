package app.airnox.vault.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.util.AttributeSet
import android.view.View
import app.airnox.vault.R
import app.airnox.vault.transport.QrBacking
import app.airnox.vault.transport.QrRaster
import app.airnox.vault.transport.QrSymbol
import com.google.android.material.color.MaterialColors
import kotlin.math.min

/** One QR symbol at the largest whole-pixel module size that fits, centred, quiet zone included. A replaced or
 * detached bitmap is recycled. */
class QrSymbolView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private var bitmap: Bitmap? = null
    private val paint = Paint().apply { isFilterBitmap = false }
    private val target = Rect()

    /** The symbol shown; null shows nothing. */
    var symbol: QrSymbol? = null
        set(value) {
            if (value === field) return
            field = value
            rebuild()
        }

    /** The light modules around the symbol, in modules. */
    var quietZoneModules: Int = QrSymbol.QUIET_ZONE_MODULES
        set(value) {
            if (value == field) return
            field = value
            rebuild()
        }

    /** How bright the light field is painted. */
    var backing: QrBacking = QrBacking.WHITE
        set(value) {
            if (value == field) return
            field = value
            rebuild()
        }

    init {
        val a = context.obtainStyledAttributes(attrs, R.styleable.QrSymbolView)
        try {
            quietZoneModules = a.getInt(R.styleable.QrSymbolView_qrQuietZone, QrSymbol.QUIET_ZONE_MODULES)
            backing = QrBacking.entries[a.getInt(R.styleable.QrSymbolView_qrBacking, QrBacking.WHITE.ordinal)]
        } finally {
            a.recycle()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val widthLimit = limit(widthMeasureSpec)
        val heightLimit = limit(heightMeasureSpec)
        val side = when {
            widthLimit != null && heightLimit != null -> min(widthLimit, heightLimit)
            else -> widthLimit ?: heightLimit ?: suggestedMinimumWidth
        }
        setMeasuredDimension(resolveSize(side, widthMeasureSpec), resolveSize(side, heightMeasureSpec))
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (bitmap == null) rebuild()
    }

    override fun onDetachedFromWindow() {
        dropBitmap()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val innerWidth = width - paddingLeft - paddingRight
        val innerHeight = height - paddingTop - paddingBottom
        if (isInEditMode) {
            paint.color = MaterialColors.getColor(this, R.attr.anxColorSurfaceAlt)
            val side = min(innerWidth, innerHeight)
            target.set(0, 0, side, side)
            target.offset(paddingLeft + (innerWidth - side) / 2, paddingTop + (innerHeight - side) / 2)
            canvas.drawRect(target, paint)
            return
        }
        val shown = bitmap ?: return
        val blit = qrPlacement(innerWidth, innerHeight, shown.width, shown.height)
        val left = paddingLeft + blit.left
        val top = paddingTop + blit.top
        target.set(left, top, left + shown.width * blit.scale, top + shown.height * blit.scale)
        canvas.drawBitmap(shown, null, target, paint)
    }

    private fun rebuild() {
        dropBitmap()
        val shown = symbol
        if (shown != null) {
            // One pixel per module: the raster carries the geometry and the draw carries the scale.
            val raster = QrRaster.of(shown, modulePixels = 1, quietZoneModules = quietZoneModules)
            // Mutable, so that it can be wiped when it goes.
            bitmap = Bitmap.createBitmap(raster.width, raster.height, Bitmap.Config.ARGB_8888).apply {
                setPixels(raster.toArgb(backing), 0, raster.width, 0, 0, raster.width, raster.height)
            }
        }
        invalidate()
    }

    // A frame may carry a signed body: its pixels are overwritten before the bitmap is released.
    private fun dropBitmap() {
        bitmap?.let {
            it.eraseColor(Color.TRANSPARENT)
            it.recycle()
        }
        bitmap = null
    }

    private companion object {
        fun limit(spec: Int): Int? =
            if (MeasureSpec.getMode(spec) == MeasureSpec.UNSPECIFIED) null else MeasureSpec.getSize(spec)
    }
}

/** Where a [bitmapWidth] x [bitmapHeight] bitmap lands in a [width] x [height] area: scaled by the largest whole
 * number that fits both axes and never below 1, centred, never left of or above the area. */
internal fun qrPlacement(width: Int, height: Int, bitmapWidth: Int, bitmapHeight: Int): Blit {
    val scale = maxOf(1, minOf(width / bitmapWidth, height / bitmapHeight))
    val left = maxOf(0, (width - bitmapWidth * scale) / 2)
    val top = maxOf(0, (height - bitmapHeight * scale) / 2)
    return Blit(left, top, scale)
}

/** A bitmap's place in an area: its top-left corner and its whole-number scale. */
internal data class Blit(val left: Int, val top: Int, val scale: Int)
