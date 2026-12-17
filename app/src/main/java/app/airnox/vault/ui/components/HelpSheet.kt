package app.airnox.vault.ui.components

import android.view.LayoutInflater
import android.view.View
import androidx.annotation.MainThread
import app.airnox.vault.R
import app.airnox.vault.databinding.DialogHelpBinding
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog

/** A [HelpTopic] in a bottom sheet (`dialog_help.xml`), opened by the help control on a title row, beside a
 * caption, or in a Compose scaffold. It is a [ScreenSheet]: one at a time, secure over a secure screen, gone with
 * the screen and on a lock. Main thread only. */
object HelpSheet {

    /** Makes [button], a help control beside a caption, open [topic], and names it "About" the topic's title. */
    @MainThread
    fun bind(button: View, topic: HelpTopic) {
        val context = button.context
        button.contentDescription = context.getString(R.string.components_help_about_topic, context.getString(topic.title))
        button.setOnClickListener { show(it, topic) }
    }

    /** Shows [topic] over [anchor]'s screen; false, showing nothing, while another sheet shows. */
    @MainThread
    fun show(anchor: View, topic: HelpTopic): Boolean = ScreenSheet.show(anchor) { context ->
        BottomSheetDialog(context, R.style.ThemeOverlay_AirNox_BottomSheetDialog).apply {
            val binding = DialogHelpBinding.inflate(LayoutInflater.from(this.context))
            binding.helpTitle.setText(topic.title)
            binding.helpBody.setText(topic.body)
            binding.helpClose.setOnClickListener { dismiss() }
            setContentView(binding.root)
            setCancelable(true)
            setCanceledOnTouchOutside(true)
            behavior.skipCollapsed = true
            behavior.state = BottomSheetBehavior.STATE_EXPANDED
        }
    } != null
}
