package app.airnox.vault.ui.components

import android.content.Context
import android.content.res.ColorStateList
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.AttrRes
import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import androidx.core.content.ContextCompat
import app.airnox.vault.R
import com.google.android.material.color.MaterialColors

/** A tinted notice (HintCard): words on a wash of the [tone]'s colour, with an optional picture above them at the
 * drawable's own size and an optional mark before them at the standard icon size, both in that colour. Main thread
 * only. */
class NoticeView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs, 0, R.style.Widget_AirNox_Notice) {

    private val icon: ImageView
    private val mark: ImageView
    private val words: TextView

    init {
        LayoutInflater.from(context).inflate(R.layout.view_notice, this, true)
        icon = findViewById(R.id.notice_icon)
        mark = findViewById(R.id.notice_mark)
        words = findViewById(R.id.notice_text)
    }

    var text: CharSequence
        get() = words.text
        set(value) {
            words.text = value
        }

    var tone: NoticeTone = NoticeTone.Info
        set(value) {
            field = value
            backgroundTintList = ContextCompat.getColorStateList(context, washOf(value))
            val colour = ColorStateList.valueOf(MaterialColors.getColor(this, value.colourAttr))
            icon.imageTintList = colour
            mark.imageTintList = colour
        }

    /** The picture above the words; 0 for none. */
    @DrawableRes
    var iconRes: Int = 0
        set(value) {
            field = value
            icon.show(value)
        }

    /** The mark before the words, for a notice read in passing; 0 for none. */
    @DrawableRes
    var leadingIconRes: Int = 0
        set(value) {
            field = value
            mark.show(value)
        }

    init {
        val a = context.obtainStyledAttributes(attrs, R.styleable.NoticeView)
        try {
            text = a.getText(R.styleable.NoticeView_android_text) ?: ""
            tone = NoticeTone.entries[a.getInt(R.styleable.NoticeView_noticeTone, NoticeTone.Info.ordinal)]
            iconRes = a.getResourceId(R.styleable.NoticeView_android_icon, 0)
            leadingIconRes = a.getResourceId(R.styleable.NoticeView_leadingIcon, 0)
        } finally {
            a.recycle()
        }
    }

    private fun ImageView.show(@DrawableRes res: Int) {
        if (res == 0) setImageDrawable(null) else setImageResource(res)
        visibility = if (res == 0) View.GONE else View.VISIBLE
    }

    private companion object {
        @ColorRes
        fun washOf(tone: NoticeTone): Int = when (tone) {
            NoticeTone.Info -> R.color.anx_wash_notice_info
            NoticeTone.Warning -> R.color.anx_wash_notice_warning
            NoticeTone.Danger -> R.color.anx_wash_notice_danger
            NoticeTone.Success -> R.color.anx_wash_notice_success
        }
    }
}

/** The theme's colour role for a tone, as the composables' `NoticeTone.color()`. */
@get:AttrRes
internal val NoticeTone.colourAttr: Int
    get() = when (this) {
        NoticeTone.Info -> R.attr.anxColorAccent
        NoticeTone.Warning -> R.attr.anxColorWarning
        NoticeTone.Danger -> R.attr.anxColorDanger
        NoticeTone.Success -> R.attr.anxColorSuccess
    }
