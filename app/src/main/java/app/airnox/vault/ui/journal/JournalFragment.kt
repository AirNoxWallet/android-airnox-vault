package app.airnox.vault.ui.journal

import android.content.ClipData
import android.content.ClipboardManager
import android.content.res.Resources
import android.os.Bundle
import android.text.format.DateFormat
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import androidx.activity.addCallback
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import androidx.core.view.isVisible
import androidx.core.widget.NestedScrollView
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.airnox.vault.R
import app.airnox.vault.chain.HumanHashInput
import app.airnox.vault.databinding.ItemJournalDayGroupBinding
import app.airnox.vault.databinding.ItemJournalEntryBinding
import app.airnox.vault.databinding.ScreenJournalBinding
import app.airnox.vault.databinding.ScreenJournalEntryBinding
import app.airnox.vault.databinding.ScreenJournalListBinding
import app.airnox.vault.text.ProtocolText
import app.airnox.vault.text.UiMessage
import app.airnox.vault.ui.components.ClickLabel
import app.airnox.vault.ui.components.AddressBlockView
import app.airnox.vault.ui.components.FieldRowView
import app.airnox.vault.ui.components.lineParts
import app.airnox.vault.ui.shell.WorkspaceSeams
import app.airnox.vault.ui.shell.dressFrom
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Date
import kotlinx.coroutines.launch

/** The journal screen (`screen_journal.xml`): binds [JournalController]'s state to the list and to an entry's
 * page, and forwards the person's choices to it. */
class JournalFragment(
    private val seams: JournalSeams,
    private val workspace: WorkspaceSeams,
) : Fragment(R.layout.screen_journal) {
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val binding = ScreenJournalBinding.bind(view)
        val list = binding.list
        val page = binding.entry
        val controller = JournalController(seams, viewLifecycleOwner.lifecycleScope)
        list.root.dressFrom(workspace, viewLifecycleOwner)
        page.root.dressFrom(workspace, viewLifecycleOwner)

        list.filterImportant.setOnClickListener { controller.showImportant(true) }
        list.filterEverything.setOnClickListener { controller.showImportant(false) }
        val sheet = JournalFilterSheet(controller)
        list.filterWallet.setOnClickListener { sheet.show(it) }
        list.filterKind.setOnClickListener { sheet.show(it) }
        // Each field reads as a button whose tap filters the journal, as the chips beside them do.
        for (field in listOf(list.filterWallet, list.filterKind)) {
            field.accessibilityDelegate = ClickLabel(Button::class.java.name) { getString(R.string.journal_filter_title) }
        }
        list.showAll.setOnClickListener { controller.showAll() }
        list.clearFilters.setOnClickListener { controller.clearFilters() }

        val scroll = list.root.findViewById<NestedScrollView>(R.id.scaffold_scroll)
        scroll.setOnScrollChangeListener(NestedScrollView.OnScrollChangeListener { v, _, _, _, _ -> v.askIfNearEnd(controller) })
        val rows = RowsBinder(list, controller::open)
        var shownEntry: JournalLine? = null

        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner) { controller.back() }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                controller.state.collect { state ->
                    list.render(state)
                    rows.render(state)
                    sheet.render(state)
                    if (state.open != shownEntry) {
                        shownEntry = state.open
                        state.open?.let { page.render(it) }
                    }
                    list.root.isVisible = state.open == null
                    page.root.isVisible = state.open != null
                    scroll.post { scroll.askIfNearEnd(controller) }
                }
            }
        }
    }
}

// Asks for the next page while less than one screen of the list is left below the viewport.
private fun NestedScrollView.askIfNearEnd(controller: JournalController) {
    val content = getChildAt(0) ?: return
    if (content.bottom - (scrollY + height) < height) controller.nearEnd()
}

private fun ScreenJournalListBinding.render(state: JournalState) {
    val res = root.resources
    filterImportant.isSelected = state.important
    filterEverything.isSelected = !state.important
    filterWallet.text = res.getString(R.string.journal_filter_wallet, walletWord(res, state))
    filterWallet.isSelected = state.wallet != JournalWalletFilter.All
    filterKind.text = res.getString(R.string.journal_filter_kind, res.getString(wordOf(state.kind)))
    filterKind.isSelected = state.kind != JournalKindFilter.ALL
    unreadableSome.isVisible = state.someUnreadable && state.lines.isNotEmpty()
    progress.isVisible = state.reading
    val blank = state.blank
    emptyNothing.isVisible = blank == JournalBlank.NOTHING_YET
    emptyImportant.isVisible = blank == JournalBlank.NOTHING_IMPORTANT
    emptyFiltered.isVisible = blank == JournalBlank.NOTHING_MATCHES
    showAll.isVisible = blank == JournalBlank.NOTHING_IMPORTANT
    clearFilters.isVisible = blank == JournalBlank.NOTHING_MATCHES
    unreadableAll.isVisible = blank == JournalBlank.UNREADABLE
    unreadableLocked.isVisible = blank == JournalBlank.LOCKED
}

private fun walletWord(res: Resources, state: JournalState): String = when (val w = state.wallet) {
    JournalWalletFilter.All -> res.getString(R.string.journal_filter_all)
    JournalWalletFilter.Deleted -> res.getString(R.string.journal_filter_deleted_wallets)
    is JournalWalletFilter.One -> state.wallets.firstOrNull { it.id == w.id }?.name.orEmpty()
}

/** The list's rows, each day's in its own card: appended page by page under one generation, rebuilt when a new one starts. */
private class RowsBinder(private val list: ScreenJournalListBinding, private val open: (Long) -> Unit) {
    private var generation = -1
    private var shown = 0
    private var lastDay: Long? = null
    private var dayRows: ViewGroup? = null

    fun render(state: JournalState) {
        val rows = list.rows
        if (state.listGeneration != generation) {
            rows.removeAllViews()
            generation = state.listGeneration
            shown = 0
            lastDay = null
            dayRows = null
        }
        val inflater = LayoutInflater.from(rows.context)
        for (line in state.lines.drop(shown)) {
            if (line.epochDay != lastDay) {
                val group = ItemJournalDayGroupBinding.inflate(inflater, rows, false)
                group.day.text = dayWord(rows.resources, line.epochDay, state.today)
                rows.addView(group.root)
                dayRows = group.dayRows
                lastDay = line.epochDay
            }
            val card = checkNotNull(dayRows)
            val row = ItemJournalEntryBinding.inflate(inflater, card, false)
            row.bind(line)
            row.root.setOnClickListener { open(line.entry.seq) }
            card.addView(row.root)
        }
        shown = state.lines.size
    }
}

private fun ItemJournalEntryBinding.bind(line: JournalLine) {
    val res = root.resources
    val record = line.entry.record
    root.isActivated = line.greyed
    badge.setImageResource(iconOf(record.kind))
    badge.role = roleOf(line)
    title.text = titleOf(record, line.peerName).journalText(res)
    val second = subtitleOf(line)
    subtitle.isVisible = second != null
    subtitle.text = second?.journalText(res)
    val third = amountLineOf(record)
    amount.isVisible = third != null
    amount.text = third?.journalText(res)
    time.text = DateFormat.getTimeFormat(root.context).format(Date(record.atMs))
}

private fun ScreenJournalEntryBinding.render(line: JournalLine) {
    val inflater = LayoutInflater.from(root.context)
    val res = root.resources
    val detail = detailOf(line)
    entryHeading.text = res.getString(
        R.string.journal_entry_heading,
        ProtocolText.of(detail.seq.toString()),
        DateFormat.getMediumDateFormat(root.context).format(Date(detail.atMs)),
        DateFormat.getTimeFormat(root.context).format(Date(detail.atMs)),
    )
    entryWallet.isVisible = detail.wallet != null
    detail.wallet?.let { entryWallet.setLine(res.getString(R.string.journal_field_wallet, FieldRowView.SLOT), it.journalText(res)) }
    entryBadge.setImageResource(iconOf(line.entry.record.kind))
    entryBadge.role = roleOf(line)
    entryTitle.text = detail.title.journalText(res)
    fields.removeAllViews()
    detail.rows.forEach { row -> fields.addView(inflater.lineOf(row, fields, res)) }
    // A record with nothing beyond its title, a wallet deleted for one, has no card under it.
    entryCard.isVisible = detail.rows.isNotEmpty()
    root.findViewById<NestedScrollView>(R.id.scaffold_scroll).scrollTo(0, 0)
}

// One line of the page: an address as a block under its label, any other value beside its label.
private fun LayoutInflater.lineOf(row: JournalDetailRow, parent: ViewGroup, res: Resources): View {
    val line = res.getString(row.label, FieldRowView.SLOT)
    val v = row.value
    if (v is JournalValue.Address) {
        val block = inflate(R.layout.item_journal_address, parent, false) as AddressBlockView
        block.label = lineParts(line).let { (before, after) -> listOf(before, after).filter { it.isNotEmpty() }.joinToString(" ") }
        block.address = v.text
        block.picture = v.network?.let { HumanHashInput.ofChainKey(it, v.text) }
        return block
    }
    val field = inflate(R.layout.item_journal_field, parent, false) as FieldRowView
    when (v) {
        is JournalValue.Words -> field.setLine(line, v.message.journalText(res))
        is JournalValue.Protocol -> {
            field.mono = true
            field.setLine(line, ProtocolText.of(v.text))
            field.copiesOnLongPress(v.text)
        }
        is JournalValue.Figure -> {
            field.mono = true
            field.setLine(line, v.message.journalText(res))
            field.secondary = v.raw?.journalText(res).orEmpty()
            field.copiesOnLongPress(v.text)
        }
        is JournalValue.Address -> Unit
    }
    return field
}

private fun View.copiesOnLongPress(value: String) {
    setOnLongClickListener {
        context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(null, value))
        true
    }
    ViewCompat.replaceAccessibilityAction(
        this,
        AccessibilityActionCompat.ACTION_LONG_CLICK,
        context.getString(R.string.journal_copy),
        null,
    )
}

private fun dayWord(res: Resources, epochDay: Long, today: Long): String = when (epochDay) {
    today -> res.getString(R.string.journal_day_today)
    today - 1 -> res.getString(R.string.journal_day_yesterday)
    else -> LocalDate.ofEpochDay(epochDay).format(
        DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(res.configuration.locales[0]),
    )
}

/** The sentence a journal message reads as; a message it places is resolved first, so no sentence is assembled. */
internal fun UiMessage.journalText(res: Resources): String = when (this) {
    is UiMessage.Words -> res.getString(id, *args.map { it.placed(res) }.toTypedArray())
    is UiMessage.Counted -> res.getQuantityString(id, count, *args.map { it.placed(res) }.toTypedArray())
    is UiMessage.Verbatim -> text
}

private fun Any.placed(res: Resources): Any = if (this is UiMessage) journalText(res) else this
