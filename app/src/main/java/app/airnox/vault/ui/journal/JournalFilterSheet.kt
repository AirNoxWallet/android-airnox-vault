package app.airnox.vault.ui.journal

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.widget.RadioButton
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import app.airnox.vault.R
import app.airnox.vault.databinding.DialogJournalFilterBinding
import app.airnox.vault.databinding.ItemJournalKindBinding
import app.airnox.vault.databinding.ItemJournalWalletChipBinding
import app.airnox.vault.ui.components.ScreenSheet
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog

/** The journal's filter sheet (`dialog_journal_filter.xml`): a radio row per Kind group and a chip per wallet,
 * each applied through [controller] on the tap; Clear filters sets both back to All, Done closes. */
internal class JournalFilterSheet(private val controller: JournalController) {
    private var dialog: BottomSheetDialog? = null
    private var kinds: List<Pair<ItemJournalKindBinding, JournalKindFilter>> = emptyList()
    private var chips: List<Pair<View, JournalWalletFilter>> = emptyList()
    private var chipsFor: Pair<List<JournalWallet>, Boolean>? = null
    private var binding: DialogJournalFilterBinding? = null

    /** Shows the sheet over [anchor]'s screen at the controller's choices; does nothing while a sheet is shown. */
    fun show(anchor: View) {
        if (dialog != null) return
        var built: BottomSheetDialog? = null
        val shown = ScreenSheet.show(anchor, onDismissed = { if (dialog === built) forget() }) { context ->
            build(context).also { built = it }
        }
        // A sheet that was built but not shown never ends through ScreenSheet: let go of it here.
        if (shown == null && built != null && dialog === built) forget()
    }

    private fun build(context: Context): BottomSheetDialog {
        val sheet = BottomSheetDialog(context, R.style.ThemeOverlay_AirNox_BottomSheetDialog)
        val inflater = LayoutInflater.from(sheet.context)
        val b = DialogJournalFilterBinding.inflate(inflater)
        kinds = JournalKindFilter.entries.map { kind ->
            val row = ItemJournalKindBinding.inflate(inflater, b.kinds, false)
            row.word.setText(wordOf(kind))
            row.hint.setText(hintOf(kind))
            row.root.setOnClickListener { controller.chooseKind(kind) }
            ViewCompat.setAccessibilityDelegate(row.root, RadioRole(row.radio))
            b.kinds.addView(row.root)
            row to kind
        }
        b.filterClear.setOnClickListener { controller.clearFilters() }
        b.filterDone.setOnClickListener { sheet.dismiss() }
        sheet.setContentView(b.root)
        sheet.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog = sheet
        binding = b
        render(controller.current)
        return sheet
    }

    /** Marks the choices in force in [state]; the wallet chips are rebuilt when the wallets on the phone change,
     * or whether to offer deleted wallets does: only when some entry is a deleted wallet's, or that is the filter. */
    fun render(state: JournalState) {
        val b = binding ?: return
        kinds.forEach { (row, kind) -> row.radio.isChecked = kind == state.kind }
        val deleted = state.deletedWallets || state.wallet == JournalWalletFilter.Deleted
        if (state.wallets to deleted != chipsFor) {
            chipsFor = state.wallets to deleted
            b.wallets.removeAllViews()
            val filters = listOf<Pair<String?, JournalWalletFilter>>(null to JournalWalletFilter.All) +
                state.wallets.map { it.name to JournalWalletFilter.One(it.id) } +
                listOfNotNull((null to JournalWalletFilter.Deleted).takeIf { deleted })
            val inflater = LayoutInflater.from(b.root.context)
            chips = filters.map { (name, filter) ->
                val chip = ItemJournalWalletChipBinding.inflate(inflater, b.wallets, false).root
                when (filter) {
                    JournalWalletFilter.All -> chip.setText(R.string.journal_filter_all)
                    JournalWalletFilter.Deleted -> chip.setText(R.string.journal_filter_deleted_wallets)
                    is JournalWalletFilter.One -> chip.text = name
                }
                chip.setOnClickListener { controller.chooseWallet(filter) }
                b.wallets.addView(chip)
                chip to filter
            }
        }
        chips.forEach { (chip, filter) -> chip.isSelected = filter == state.wallet }
    }

    private fun forget() {
        dialog = null
        binding = null
        kinds = emptyList()
        chips = emptyList()
        chipsFor = null
    }
}

// A whole row stands for its radio: a screen reader hears a radio button, and whether it is the one chosen.
private class RadioRole(private val radio: RadioButton) : AccessibilityDelegateCompat() {
    override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfoCompat) {
        super.onInitializeAccessibilityNodeInfo(host, info)
        info.className = RadioButton::class.java.name
        info.isCheckable = true
        info.isChecked = radio.isChecked
    }
}
