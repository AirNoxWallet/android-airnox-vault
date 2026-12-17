package app.airnox.vault.ui.settings

import android.app.Dialog
import android.content.DialogInterface
import android.os.Bundle
import android.view.View
import androidx.activity.addCallback
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.airnox.vault.R
import app.airnox.vault.data.AutoLockPolicy
import app.airnox.vault.data.QrFrameTime
import app.airnox.vault.journal.JournalCapacity
import app.airnox.vault.databinding.ScreenSettingsBinding
import app.airnox.vault.text.AppLanguages
import app.airnox.vault.transport.QrBacking
import app.airnox.vault.ui.components.ChoiceSheet
import app.airnox.vault.ui.components.HelpSheet
import app.airnox.vault.ui.components.HelpTopic
import app.airnox.vault.ui.components.ObscuredTouch
import app.airnox.vault.ui.components.ScreenSheet
import app.airnox.vault.ui.shell.WorkspaceSeams
import app.airnox.vault.ui.shell.dressFrom
import app.airnox.vault.ui.theme.ThemeMode
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.slider.Slider
import java.util.Locale
import kotlin.math.roundToLong
import kotlinx.coroutines.launch

/** The Settings screen (`screen_settings.xml`): binds [SettingsController]'s state to the layout and forwards the
 * person's choices to it. The auto-lock, the journal size and the language are rows that open a [ChoiceSheet]; the
 * theme row and the language row are disabled while a link is open, each with its caption saying why. */
class SettingsFragment(
    private val seams: SettingsSeams,
    private val workspace: WorkspaceSeams,
) : Fragment(R.layout.screen_settings) {

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val binding = ScreenSettingsBinding.bind(view)
        val controller = SettingsController(seams, viewLifecycleOwner.lifecycleScope)
        binding.root.dressFrom(workspace, viewLifecycleOwner)

        ThemeMode.entries.forEach { mode -> binding.chipOf(mode).setOnClickListener { controller.chooseTheme(mode) } }
        QrBacking.entries.forEach { backing ->
            binding.chipOf(backing).setOnClickListener { controller.chooseQrBacking(backing) }
        }
        binding.autolock.setOnClickListener { row ->
            val policies = AutoLockPolicy.entries
            val choices = policies.map { ChoiceSheet.Choice(getString(it.label())) }
            ChoiceSheet.show(row, R.string.settings_autolock, choices, policies.indexOf(controller.current.autoLock)) {
                controller.chooseAutoLock(policies[it])
            }
        }
        // The size sheet while it shows: closed when a size starts being applied, as the row is held then.
        var sizeSheet: Dialog? = null
        binding.journalSize.setOnClickListener { row ->
            val sizes = JournalCapacity.CHOICES
            val choices = sizes.map { ChoiceSheet.Choice(sizeWords(it)) }
            val now = sizes.indexOf(controller.current.journalCapacity)
            sizeSheet = ChoiceSheet.show(row, R.string.settings_journal_size, choices, now) {
                controller.chooseJournalSize(sizes[it])
            }
        }
        val shrink = ShrinkQuestion(controller)
        // The language sheet while it shows: a link that opens closes it, as the row it answers is held then.
        var languageSheet: Dialog? = null
        binding.language.setOnClickListener { row ->
            val state = controller.current
            // The system's first, as the empty tag; each carried language in its own words and script.
            val tags = listOf("") + state.languages
            val choices = tags.map { tag ->
                ChoiceSheet.Choice(nameOf(tag), if (tag.isEmpty()) null else Locale.forLanguageTag(tag))
            }
            languageSheet = ChoiceSheet.show(row, R.string.settings_language, choices, tags.indexOf(state.language)) {
                controller.chooseLanguage(tags[it])
            }
        }
        HelpSheet.bind(binding.unlockHelp.root, HelpTopic.UNLOCK)
        HelpSheet.bind(binding.qrBackingHelp.root, HelpTopic.QR_BACKING)
        HelpSheet.bind(binding.qrFrameTimeHelp.root, HelpTopic.QR_FRAME_TIME)

        binding.qrFrameMin.text = getString(R.string.settings_qr_frame_time_value, QrFrameTime.MIN_MS)
        binding.qrFrameMax.text = getString(R.string.settings_qr_frame_time_value, QrFrameTime.MAX_MS)
        binding.qrFrameSlider.apply {
            valueFrom = QrFrameTime.MIN_MS.toFloat()
            valueTo = QrFrameTime.MAX_MS.toFloat()
            stepSize = QrFrameTime.STEP_MS.toFloat()
            value = QrFrameTime.snap(controller.current.qrFrameMs).toFloat()
            addOnSliderTouchListener(
                object : Slider.OnSliderTouchListener {
                    override fun onStartTrackingTouch(slider: Slider) = controller.frameDragStarted()
                    override fun onStopTrackingTouch(slider: Slider) = controller.frameReleased()
                },
            )
            addOnChangeListener { _, value, fromUser -> if (fromUser) controller.frameMoved(value.roundToLong()) }
        }

        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner) { controller.back() }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                controller.state.collect { state ->
                    languageSheet?.let { if (state.linkOpen && it === ScreenSheet.current) it.dismiss() }
                    binding.render(state, nameOf(state.language))
                    sizeSheet?.let { if (state.applyingSize && it === ScreenSheet.current) it.dismiss() }
                    binding.journalSize.value = sizeWords(state.journalCapacity)
                    binding.journalSize.isEnabled = !state.applyingSize
                    shrink.render(state.shrink)
                }
            }
        }
    }

    private fun sizeWords(entries: Int): String =
        resources.getQuantityString(R.plurals.settings_journal_size_value, entries, entries)

    /** The question over a smaller journal size: shown while [SettingsState.shrink] stands, closed with it. */
    private inner class ShrinkQuestion(private val controller: SettingsController) {
        private var shown: JournalShrink? = null
        private var dialog: AlertDialog? = null

        init {
            viewLifecycleOwner.lifecycle.addObserver(
                LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_DESTROY) close()
                },
            )
        }

        fun render(ask: JournalShrink?) {
            if (ask == shown) return
            close()
            if (ask == null) return
            shown = ask
            val body = ask.removed?.let { n ->
                resources.getQuantityString(R.plurals.settings_journal_shrink_body, n.toQuantity(), n)
            } ?: resources.getQuantityString(R.plurals.settings_journal_shrink_unknown, ask.entries, ask.entries)
            val d = MaterialAlertDialogBuilder(requireContext(), R.style.ThemeOverlay_AirNox_MaterialAlertDialog_Destructive)
                .setTitle(R.string.settings_journal_shrink_title)
                .setMessage(body)
                .setPositiveButton(R.string.settings_journal_shrink_confirm) { _, _ -> controller.confirmShrink() }
                .setNegativeButton(R.string.settings_journal_shrink_cancel, null)
                .setOnDismissListener { controller.cancelShrink() }
                .create()
            // Cancel is the default, as back and a tap outside answer it too. Focused by default, so the key that leaves
            // touch mode lands on it even when the buttons stack with Remove first; and focused once the window is up,
            // since a request made before the dialog's window is shown is lost.
            d.create()
            d.getButton(DialogInterface.BUTTON_NEGATIVE).isFocusedByDefault = true
            d.setOnShowListener { d.getButton(DialogInterface.BUTTON_NEGATIVE).requestFocus() }
            d.show()
            ObscuredTouch.guard(d.getButton(DialogInterface.BUTTON_POSITIVE))
            dialog = d
        }

        private fun close() {
            dialog?.setOnDismissListener(null)
            dialog?.dismiss()
            dialog = null
            shown = null
        }
    }

    /** [tag]'s name in its own language; the system's choice for the empty tag. */
    private fun nameOf(tag: String): String = when {
        tag.isEmpty() -> getString(R.string.settings_language_system)
        else -> AppLanguages.nameOf(tag)?.let(::getString) ?: AppLanguages.platformName(tag)
    }
}

private fun ScreenSettingsBinding.render(state: SettingsState, languageName: String) {
    ThemeMode.entries.forEach {
        chipOf(it).isSelected = it == state.themeMode
        chipOf(it).isEnabled = !state.linkOpen
    }
    themeRow.isEnabled = !state.linkOpen
    themeLinked.visibility = if (state.linkOpen) View.VISIBLE else View.GONE
    language.value = languageName
    language.isEnabled = !state.linkOpen
    languageLinked.visibility = if (state.linkOpen) View.VISIBLE else View.GONE
    autolock.value = root.context.getString(state.autoLock.label())
    QrBacking.entries.forEach { chipOf(it).isSelected = it == state.qrBacking }
    qrFrameTime.value = root.context.getString(R.string.settings_qr_frame_time_value, state.qrFrameMs)
    // The thumb sits on the control's grid; a stored value off it (the store keeps any value in range) is read out
    // as stored.
    val thumb = QrFrameTime.snap(state.qrFrameMs).toFloat()
    if (qrFrameSlider.value != thumb) qrFrameSlider.value = thumb
}

// A count of entries as a plural's quantity: a count past Int's range reads as many.
private fun Long.toQuantity(): Int = coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

/** Each policy's words: exhaustive, so a new policy does not compile until it has them. */
@StringRes
private fun AutoLockPolicy.label(): Int = when (this) {
    AutoLockPolicy.IMMEDIATELY -> R.string.settings_autolock_immediately
    AutoLockPolicy.AFTER_1_MIN -> R.string.settings_autolock_1_min
    AutoLockPolicy.AFTER_5_MIN -> R.string.settings_autolock_5_min
    AutoLockPolicy.MANUAL -> R.string.settings_autolock_manual
}

/** The chip of each choice: exhaustive, so a new choice does not compile until the layout has its chip. */
private fun ScreenSettingsBinding.chipOf(mode: ThemeMode): View = when (mode) {
    ThemeMode.LIGHT -> themeLight
    ThemeMode.DARK -> themeDark
    ThemeMode.AUTO -> themeAuto
}

private fun ScreenSettingsBinding.chipOf(backing: QrBacking): View = when (backing) {
    QrBacking.WHITE -> qrBackingWhite
    QrBacking.SOFT -> qrBackingSoft
    QrBacking.DIM -> qrBackingDim
}
