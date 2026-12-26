package app.airnox.vault.ui.contacts

import android.content.DialogInterface
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import androidx.activity.addCallback
import androidx.appcompat.app.AlertDialog
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import app.airnox.vault.R
import app.airnox.vault.chain.HumanHashInput
import app.airnox.vault.databinding.ItemContactColorBinding
import app.airnox.vault.databinding.ItemContactIconBinding
import app.airnox.vault.databinding.ItemContactRowBinding
import app.airnox.vault.databinding.ItemContactWalletBinding
import app.airnox.vault.databinding.ScreenContactsBinding
import app.airnox.vault.databinding.ScreenContactsEntryBinding
import app.airnox.vault.databinding.ScreenContactsListBinding
import app.airnox.vault.text.ProtocolText
import app.airnox.vault.ui.components.ChoiceSheet
import app.airnox.vault.ui.components.ClickLabel
import app.airnox.vault.ui.components.middleTruncate
import app.airnox.vault.ui.components.text
import app.airnox.vault.ui.shell.WorkspaceSeams
import app.airnox.vault.ui.shell.dressFrom
import app.airnox.vault.wallet.CONTACT_ICON_IDS
import app.airnox.vault.wallet.NativeContactBook.Contact
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch

/** The address book screen: binds [ContactsController]'s state to the list and to a contact's page, and forwards the
 * person's choices. The controller lives as long as this fragment's view, so a lock drops it with an unsaved contact.
 * Back closes the delete question, then the contact's page, then leaves the screen. Main thread. */
class ContactsFragment(
    private val seams: ContactsSeams,
    private val workspace: WorkspaceSeams,
) : Fragment(R.layout.screen_contacts) {
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val binding = ScreenContactsBinding.bind(view)
        val list = binding.list
        val page = binding.entry
        val controller = ContactsController(seams, viewLifecycleOwner.lifecycleScope)
        list.root.dressFrom(workspace, viewLifecycleOwner)
        page.root.dressFrom(workspace, viewLifecycleOwner)

        val rows = ContactRows(controller::open)
        list.rows.adapter = rows
        list.add.setOnClickListener { controller.add() }
        list.scan.setOnClickListener { controller.scan() }
        list.retry.setOnClickListener { controller.retry() }
        list.wallet.accessibilityDelegate = ClickLabel(Button::class.java.name) { getString(R.string.contacts_wallet_title) }
        list.wallet.setOnClickListener { anchor ->
            val now = controller.state.value
            ChoiceSheet.show(
                anchor,
                R.string.contacts_wallet_title,
                now.wallets.map { ChoiceSheet.Choice(it.name) },
                now.wallets.indexOfFirst { it.id == now.walletId },
            ) { index -> now.wallets.getOrNull(index)?.let { controller.chooseWallet(it.id) } }
        }

        val entry = EntryPage(page, controller, seams)
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner) { controller.back() }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                controller.state.collect { state ->
                    list.render(state)
                    rows.submitList(state.contacts)
                    entry.render(state)
                    list.root.isVisible = state.form == null
                    page.root.isVisible = state.form != null
                }
            }
        }
    }

    /** The contact's page: its fields filled once per opening, its pickers, its wallets, and the delete question. */
    private inner class EntryPage(
        private val page: ScreenContactsEntryBinding,
        private val controller: ContactsController,
        seams: ContactsSeams,
    ) {
        private val colors = ColorPicker(palette(page.root), controller::color)
        private val icons = IconPicker(controller::icon)
        private var filled = -1
        private var question: AlertDialog? = null

        init {
            page.colors.adapter = colors
            page.icons.adapter = icons
            page.titleField.counterMaxLength = seams.limits.titleMaxChars
            page.notesField.counterMaxLength = seams.limits.notesMaxChars
            page.address.doAfterTextChanged { controller.address(it.toString()) }
            page.title.doAfterTextChanged { controller.title(it.toString()) }
            page.notes.doAfterTextChanged { controller.notes(it.toString()) }
            page.save.setOnClickListener { controller.save() }
            page.delete.setOnClickListener { controller.askDelete() }
        }

        fun render(state: ContactsState) {
            val form = state.form
            if (form == null) {
                filled = -1
                ask(null)
                return
            }
            if (form.id != filled) {
                filled = form.id
                page.address.setText(form.address)
                page.title.setText(form.title)
                page.notes.setText(form.notes)
                page.root.findViewById<View>(R.id.scaffold_scroll).scrollTo(0, 0)
            }
            page.root.title = getString(if (form.editing == null) R.string.contacts_new_title else R.string.contacts_edit_title)
            page.scanned.isVisible = form.scanned
            val unknown = form.chainKey == null && form.address.isNotBlank()
            page.addressField.error = if (unknown) getString(R.string.contacts_problem_address) else null
            val picture = form.chainKey?.let { HumanHashInput.ofChainKey(it, form.address.trim()) }
            page.preview.isVisible = form.chainKey != null
            page.preview.address = form.address.trim()
            page.preview.picture = picture
            val family = form.chainKey?.let(::contactFamilyName)
            page.family.isVisible = family != null
            if (family != null) page.family.text = getString(R.string.contacts_family, getString(family))
            colors.picked = form.color
            icons.picked = form.icon
            renderWallets(state, form)
            page.problem.isVisible = form.problem != null
            form.problem?.let { page.problem.text = it.text(resources) }
            for (field in listOf(page.address, page.title, page.notes)) field.isEnabled = !form.saving
            page.save.isEnabled = form.canSave
            page.delete.isVisible = form.editing != null
            page.delete.isEnabled = !form.saving
            ask(form.takeIf { it.deleteAsked })
        }

        // One box per wallet for a new contact on a phone with several; rebuilt when the wallets change.
        private fun renderWallets(state: ContactsState, form: ContactForm) {
            val offered = form.editing == null && state.wallets.size > 1
            page.walletsCaption.isVisible = offered
            page.wallets.isVisible = offered
            if (!offered) return
            if (page.wallets.tag != state.wallets) {
                page.wallets.tag = state.wallets
                page.wallets.removeAllViews()
                val inflater = LayoutInflater.from(page.wallets.context)
                for (wallet in state.wallets) {
                    val box = ItemContactWalletBinding.inflate(inflater, page.wallets, true).root
                    box.text = wallet.name
                    box.tag = wallet.id
                    box.setOnClickListener { controller.toggleWallet(wallet.id) }
                }
            }
            for (index in 0 until page.wallets.childCount) {
                val box = ItemContactWalletBinding.bind(page.wallets.getChildAt(index)).root
                box.isChecked = (box.tag as? String) in form.wallets
                box.isEnabled = !form.saving
            }
        }

        // The delete question for [form], or none: shown once per asking, dismissed when the state drops it.
        private fun ask(form: ContactForm?) {
            if (form == null) {
                question?.let {
                    question = null
                    it.dismiss()
                }
                return
            }
            if (question != null) return
            val dialog = MaterialAlertDialogBuilder(
                requireContext(),
                R.style.ThemeOverlay_AirNox_MaterialAlertDialog_Destructive,
            )
                .setTitle(getString(R.string.contacts_delete_title, form.title))
                .setMessage(R.string.contacts_delete_body)
                .setPositiveButton(R.string.contacts_delete, null)
                .setNegativeButton(R.string.contacts_delete_keep, null)
                .setOnDismissListener {
                    if (question != null) {
                        question = null
                        controller.cancelDelete()
                    }
                }
                .show()
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener { controller.delete() }
            question = dialog
        }
    }
}

private fun ScreenContactsListBinding.render(state: ContactsState) {
    val res = root.resources
    wallet.text = res.getString(R.string.contacts_wallet, state.wallet?.name.orEmpty())
    wallet.isVisible = state.wallets.size > 1
    unreadable.isVisible = state.unreadable
    retry.isVisible = state.unreadable
    progress.isVisible = state.reading && state.contacts.isEmpty() && !state.unreadable
    empty.isVisible = !state.reading && !state.unreadable && state.contacts.isEmpty()
    rows.isVisible = state.contacts.isNotEmpty()
    add.isVisible = state.walletId != null && !state.unreadable
}

/** A colour of the contact palette: the resource's colour, and the "#RRGGBB" a book stores for it. */
private class PaletteColour(val argb: Int) {
    val hex: String = "#%06X".format(argb and RGB)
}

// The contact palette, read from the resources in its order.
private fun palette(view: View): List<PaletteColour> {
    val colours = view.resources.obtainTypedArray(R.array.contact_palette)
    try {
        return List(colours.length()) { index -> PaletteColour(colours.getColor(index, 0)) }
    } finally {
        colours.recycle()
    }
}

private const val RGB = 0xFFFFFF

/** The list's rows; a tap on one reports its address. */
private class ContactRows(private val open: (String) -> Unit) : ListAdapter<Contact, ContactRows.Row>(DIFF) {
    class Row(val binding: ItemContactRowBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Row =
        Row(ItemContactRowBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: Row, position: Int) {
        val contact = getItem(position)
        val row = holder.binding
        row.badge.show(contact.color, contact.icon)
        row.title.text = contact.title
        row.address.text = ProtocolText.of(middleTruncate(contact.address))
        val firstLine = contact.notes.lineSequence().firstOrNull().orEmpty()
        row.notes.isVisible = firstLine.isNotEmpty()
        row.notes.text = firstLine
        row.root.setOnClickListener { open(contact.address) }
    }

    private companion object {
        val DIFF = object : DiffUtil.ItemCallback<Contact>() {
            override fun areItemsTheSame(old: Contact, new: Contact): Boolean = old.address == new.address
            override fun areContentsTheSame(old: Contact, new: Contact): Boolean = old == new
        }
    }
}

/** The colour picker's cells: the palette in order, the [picked] one ringed; a tap reports the cell's colour. */
private class ColorPicker(
    private val palette: List<PaletteColour>,
    private val pick: (String) -> Unit,
) : RecyclerView.Adapter<ColorPicker.Cell>() {
    class Cell(val binding: ItemContactColorBinding) : RecyclerView.ViewHolder(binding.root)

    var picked: String = ""
        set(value) {
            if (field == value) return
            val before = palette.indexOfFirst { it.hex == field }
            field = value
            if (before >= 0) notifyItemChanged(before)
            palette.indexOfFirst { it.hex == value }.takeIf { it >= 0 }?.let(::notifyItemChanged)
        }

    override fun getItemCount(): Int = palette.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Cell =
        Cell(ItemContactColorBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: Cell, position: Int) {
        val colour = palette[position]
        val hex = colour.hex
        val cell = holder.binding
        ViewCompat.setBackgroundTintList(cell.swatch, ColorStateList.valueOf(colour.argb))
        cell.root.isSelected = hex == picked
        cell.root.contentDescription =
            cell.root.resources.getString(R.string.contacts_color_item, ProtocolText.of(position + 1))
        cell.root.setOnClickListener { pick(hex) }
    }
}

/** The icon picker's cells: the contact icons in the set's order, the [picked] one ringed; a tap reports its id. */
private class IconPicker(private val pick: (String) -> Unit) : RecyclerView.Adapter<IconPicker.Cell>() {
    class Cell(val binding: ItemContactIconBinding) : RecyclerView.ViewHolder(binding.root)

    var picked: String = ""
        set(value) {
            if (field == value) return
            val before = CONTACT_ICON_IDS.indexOf(field)
            field = value
            if (before >= 0) notifyItemChanged(before)
            CONTACT_ICON_IDS.indexOf(value).takeIf { it >= 0 }?.let(::notifyItemChanged)
        }

    override fun getItemCount(): Int = CONTACT_ICON_IDS.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Cell =
        Cell(ItemContactIconBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: Cell, position: Int) {
        val id = CONTACT_ICON_IDS[position]
        val cell = holder.binding.root
        contactIconOf(id)?.let(cell::setImageResource)
        cell.isSelected = id == picked
        cell.contentDescription = cell.resources.getString(R.string.contacts_icon_item, ProtocolText.of(position + 1))
        cell.setOnClickListener { pick(id) }
    }
}
