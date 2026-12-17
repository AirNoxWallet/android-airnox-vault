package app.airnox.vault.ui.components

import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import app.airnox.vault.R
import app.airnox.vault.transport.QrScanStats
import com.google.android.material.progressindicator.LinearProgressIndicator

/** The per-message scan progress (QrScanProgress): once the message's total is known, a bar and "received / total
 * (left, %)" over its DISTINCT frames; before that, the waiting line. Main thread only. */
class QrScanProgressView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs, 0, R.style.Widget_AirNox_QrScanProgress) {

    private val bar: LinearProgressIndicator
    private val frames: FieldRowView
    private val codesRead: FieldRowView
    private val foreign: NoticeView

    init {
        LayoutInflater.from(context).inflate(R.layout.view_qr_scan_progress, this, true)
        bar = findViewById(R.id.scan_bar)
        frames = findViewById(R.id.scan_frames)
        codesRead = findViewById(R.id.scan_codes_read)
        foreign = findViewById(R.id.scan_foreign)
    }

    /** The scan's counts shown. */
    var stats: QrScanStats = QrScanStats()
        set(value) {
            field = value
            show(value)
        }

    init {
        show(stats)
    }

    private fun show(shown: QrScanStats) {
        if (shown.total > 0) {
            // The bar clamps a count past the total to full.
            bar.max = shown.total
            bar.setProgressCompat(shown.received, false)
            bar.visibility = View.VISIBLE
            val left = shown.total - shown.received
            val percent = shown.received * PERCENT / shown.total
            frames.value = resources.getQuantityString(
                R.plurals.components_frames_progress,
                left,
                shown.received,
                shown.total,
                left,
                percent,
            )
        } else {
            bar.visibility = View.GONE
            frames.value = resources.getString(R.string.components_frames_waiting)
        }
        codesRead.value = shown.decoded.toString()
        val pointedElsewhere = shown.decoded == 0 && shown.foreign >= FOREIGN_SYMBOL_HINT_AT
        foreign.visibility = if (pointedElsewhere) View.VISIBLE else View.GONE
    }

    private companion object {
        const val PERCENT = 100
    }
}
