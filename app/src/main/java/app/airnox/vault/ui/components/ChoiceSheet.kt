package app.airnox.vault.ui.components

import android.app.Dialog
import android.view.LayoutInflater
import android.view.View
import androidx.annotation.MainThread
import androidx.annotation.StringRes
import app.airnox.vault.R
import app.airnox.vault.databinding.DialogChoiceBinding
import app.airnox.vault.databinding.ItemChoiceBinding
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import java.util.Locale

/** One choice among a few, asked in a bottom sheet (`dialog_choice.xml`, a row of `item_choice.xml` per choice):
 * the question, the choices with the current one checked, and a tap on one as the answer, which closes the sheet
 * and then reaches the caller. Main thread only. */
object ChoiceSheet {

    /** A choice's words, and the language they are in when it is not the screen's (a language's own name). */
    class Choice(val label: CharSequence, val locale: Locale? = null)

    /** Shows [title] over [choices] above [anchor]'s screen, [chosen] checked (none when it is no index of them);
     * [onChoose] hears the index tapped, after the sheet has closed. */
    @MainThread
    fun show(
        anchor: View,
        @StringRes title: Int,
        choices: List<Choice>,
        chosen: Int,
        onChoose: (Int) -> Unit,
    ): Dialog? =
        ScreenSheet.show(anchor) { context ->
            BottomSheetDialog(context, R.style.ThemeOverlay_AirNox_BottomSheetDialog).apply {
                val inflater = LayoutInflater.from(this.context)
                val binding = DialogChoiceBinding.inflate(inflater)
                binding.choiceTitle.setText(title)
                choices.forEachIndexed { index, choice ->
                    val row = ItemChoiceBinding.inflate(inflater, binding.choiceList, true).root
                    row.text = choice.label
                    choice.locale?.let { row.textLocale = it }
                    row.isChecked = index == chosen
                    row.setOnClickListener {
                        dismiss()
                        onChoose(index)
                    }
                }
                setContentView(binding.root)
                setCancelable(true)
                setCanceledOnTouchOutside(true)
                behavior.skipCollapsed = true
                behavior.state = BottomSheetBehavior.STATE_EXPANDED
            }
        }
}
