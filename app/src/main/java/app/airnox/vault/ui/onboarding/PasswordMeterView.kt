package app.airnox.vault.ui.onboarding

import android.content.Context
import android.content.res.ColorStateList
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.AttrRes
import androidx.annotation.StringRes
import androidx.core.view.ViewCompat
import app.airnox.vault.R
import app.airnox.vault.ui.components.text
import com.google.android.material.color.MaterialColors

/** The meter's segments: the four steps [PasswordLevel] has, and the score's upper bound. */
const val PASSWORD_METER_SEGMENTS = 4

/** The password strength meter (PasswordMeter): four segments, the word for the step they add up to, and every
 * problem at once under it. Main thread only. */
class PasswordMeterView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs, 0, R.style.Widget_AirNox_PasswordMeter) {

    private val segments: List<View>
    private val level: TextView
    private val problems: LinearLayout

    init {
        LayoutInflater.from(context).inflate(R.layout.view_password_meter, this, true)
        segments = listOf(R.id.meter_segment_1, R.id.meter_segment_2, R.id.meter_segment_3, R.id.meter_segment_4)
            .map { findViewById(it) }
        check(segments.size == PASSWORD_METER_SEGMENTS)
        level = findViewById(R.id.meter_level)
        problems = findViewById(R.id.meter_problems)
        ViewCompat.setStateDescription(level, resources.getString(R.string.onboarding_strength_role))
    }

    /** The verdict shown. */
    var verdict: PasswordVerdict = PasswordVerdict(score = 0, level = PasswordLevel.WEAK, problems = emptyList())
        set(value) {
            field = value
            show(value)
        }

    init {
        show(verdict)
    }

    private fun show(shown: PasswordVerdict) {
        val tone = MaterialColors.getColor(this, toneOf(shown.level))
        val unlit = MaterialColors.getColor(this, R.attr.anxColorBorder)
        segments.forEachIndexed { index, segment ->
            segment.backgroundTintList = ColorStateList.valueOf(if (index < shown.score) tone else unlit)
        }
        level.setText(spokenOf(shown.level))
        level.setTextColor(tone)
        problems.removeAllViews()
        val inflater = LayoutInflater.from(context)
        for (problem in shown.problems) {
            val line = inflater.inflate(R.layout.item_password_problem, problems, false) as TextView
            line.text = problem.message.text(resources)
            problems.addView(line)
        }
        problems.visibility = if (shown.problems.isEmpty()) View.GONE else View.VISIBLE
    }

    private companion object {
        @AttrRes
        fun toneOf(level: PasswordLevel): Int = when (level) {
            PasswordLevel.WEAK -> R.attr.anxColorDanger
            PasswordLevel.FAIR -> R.attr.anxColorWarning
            PasswordLevel.GOOD, PasswordLevel.STRONG -> R.attr.anxColorSuccess
        }

        @StringRes
        fun spokenOf(level: PasswordLevel): Int = when (level) {
            PasswordLevel.WEAK -> R.string.onboarding_strength_weak
            PasswordLevel.FAIR -> R.string.onboarding_strength_fair
            PasswordLevel.GOOD -> R.string.onboarding_strength_good
            PasswordLevel.STRONG -> R.string.onboarding_strength_strong
        }
    }
}
