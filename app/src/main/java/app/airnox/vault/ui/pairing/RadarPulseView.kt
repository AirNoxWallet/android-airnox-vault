package app.airnox.vault.ui.pairing

import android.animation.Animator
import android.animation.AnimatorInflater
import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import app.airnox.vault.R

/** The pulsing "discoverable" mark of the BLE peripheral (RadarPulse): a ring in the accent that grows from the
 * core and fades, once per `radar_period`, around the pairing picture. The motion is fixed, so it is the XML
 * animator `radar_ring`; this view only runs it while it is attached and shown, and stops it otherwise. */
class RadarPulseView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs, 0, R.style.Widget_AirNox_RadarPulse) {

    private val ring: View
    private val pulse: Animator

    init {
        LayoutInflater.from(context).inflate(R.layout.view_radar_pulse, this, true)
        ring = findViewById(R.id.radar_ring)
        pulse = AnimatorInflater.loadAnimator(context, R.animator.radar_ring).apply { setTarget(ring) }
    }

    /** Whether the ring is moving now. */
    val isPulsing: Boolean get() = pulse.isStarted

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        follow(isShown)
    }

    override fun onDetachedFromWindow() {
        follow(false)
        super.onDetachedFromWindow()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        follow(isVisible && isAttachedToWindow)
    }

    private fun follow(run: Boolean) {
        if (run && !pulse.isStarted && !isInEditMode) pulse.start()
        if (!run && pulse.isStarted) pulse.cancel()
    }
}
