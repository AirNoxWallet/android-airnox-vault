package app.airnox.vault.ui.address

import android.content.res.ColorStateList
import android.content.res.Resources
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.Button
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import androidx.viewbinding.ViewBinding
import app.airnox.vault.R
import app.airnox.vault.databinding.ItemAddressAddBinding
import app.airnox.vault.databinding.ItemAddressCaptionBinding
import app.airnox.vault.databinding.ItemAddressNoticeBinding
import app.airnox.vault.databinding.ItemAddressRowBinding
import app.airnox.vault.databinding.ItemAddressTextBinding
import app.airnox.vault.text.ProtocolText
import app.airnox.vault.ui.components.ClickLabel
import app.airnox.vault.ui.components.NoticeTone
import app.airnox.vault.ui.components.captionCase
import app.airnox.vault.ui.components.middleTruncate

/** The address tree's lines ([AddressItem]) as views: one layout per kind, a line kept by its id while the page
 * around it changes. */
class AddressTreeAdapter(
    private val onOpen: (ChainSpec, AddressBranch, AddressEntry) -> Unit,
    private val onAdd: (ChainSpec) -> Unit,
) : RecyclerView.Adapter<AddressTreeAdapter.Line>() {

    /** The lines shown now. */
    var currentList: List<AddressItem> = emptyList()
        private set

    /** Shows [items], moving only the lines that changed. */
    fun submitList(items: List<AddressItem>) {
        val old = currentList
        currentList = items
        DiffUtil.calculateDiff(Diff(old, items)).dispatchUpdatesTo(this)
    }

    override fun getItemCount(): Int = currentList.size

    private fun getItem(position: Int): AddressItem = currentList[position]

    private class Diff(private val old: List<AddressItem>, private val new: List<AddressItem>) : DiffUtil.Callback() {
        override fun getOldListSize() = old.size
        override fun getNewListSize() = new.size
        override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int) = old[oldItemPosition].id == new[newItemPosition].id
        override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int) = old[oldItemPosition] == new[newItemPosition]
    }

    /** One line's view; [bind] sets it from its item. */
    abstract class Line(binding: ViewBinding) : RecyclerView.ViewHolder(binding.root) {
        abstract fun bind(item: AddressItem)
    }

    override fun getItemViewType(position: Int): Int = when (getItem(position)) {
        is AddressItem.Caption -> CAPTION
        is AddressItem.Row -> ROW
        is AddressItem.NotDerivable, is AddressItem.Declined -> NOTICE
        is AddressItem.AllHidden, AddressItem.Footer -> TEXT
        is AddressItem.AddMore -> ADD
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Line {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            CAPTION -> CaptionLine(ItemAddressCaptionBinding.inflate(inflater, parent, false))
            ROW -> RowLine(ItemAddressRowBinding.inflate(inflater, parent, false))
            NOTICE -> NoticeLine(ItemAddressNoticeBinding.inflate(inflater, parent, false))
            TEXT -> TextLine(ItemAddressTextBinding.inflate(inflater, parent, false))
            else -> AddLine(ItemAddressAddBinding.inflate(inflater, parent, false))
        }
    }

    override fun onBindViewHolder(holder: Line, position: Int) = holder.bind(getItem(position))

    private class CaptionLine(private val binding: ItemAddressCaptionBinding) : Line(binding) {
        override fun bind(item: AddressItem) {
            val caption = item as AddressItem.Caption
            val res = binding.root.resources
            binding.root.text = when (caption.spec.coordinate) {
                // The branch's word is translated, so it takes the capitals of the language it resolved in.
                Coordinate.ADDRESS_INDEX -> res.getString(
                    R.string.address_branch_caption,
                    captionCase(res.getString(caption.branch.label), res.configuration.locales[0]),
                    ProtocolText.of(caption.spec.branchPath(caption.branch)),
                )
                Coordinate.ACCOUNT -> res.getString(R.string.address_accounts_caption)
            }
        }
    }

    private inner class RowLine(private val binding: ItemAddressRowBinding) : Line(binding) {
        private var shown: AddressItem.Row? = null
        private var described = ""
        private val accent = ViewCompat.getBackgroundTintList(binding.labelDot)

        init {
            binding.root.setOnClickListener { shown?.let { onOpen(it.spec, it.branch, it.entry) } }
            binding.root.accessibilityDelegate = ClickLabel(Button::class.java.name) { described }
        }

        override fun bind(item: AddressItem) {
            val row = item as AddressItem.Row
            shown = row
            val res = binding.root.resources
            val entry = row.entry
            val coordinate = coordinateCaption(res, row.spec.coordinate, entry.index)
            described = res.getString(R.string.address_open_row, coordinate)
            binding.coordinate.text = coordinate
            binding.label.isVisible = row.labelName != null
            binding.labelName.text = row.labelName
            val colour = row.labelColor?.let(::labelColourOf)
            binding.labelDot.isVisible = row.labelColor != null
            // A colour the label carries is the person's own; one that does not parse keeps the layout's accent.
            ViewCompat.setBackgroundTintList(binding.labelDot, colour?.let { ColorStateList.valueOf(it) } ?: accent)
            binding.coldBadge.isVisible = entry.cold
            binding.web3Badge.isVisible = entry.web3Used
            binding.hiddenBadge.isVisible = entry.hidden
            binding.address.text = middleTruncate(entry.encoded)
            // Each part is dimmed, not the row, whose own alpha is the item animator's: it fades an added or changed row in
            // to 1. The hidden tag is left out: it says why the rest is dim, so it has to read.
            val emphasis = if (entry.hidden) ResourcesCompat.getFloat(res, R.dimen.emphasis_hidden) else 1f
            for (part in listOf(
                binding.coordinate, binding.label, binding.coldBadge, binding.web3Badge, binding.address, binding.chevron,
            )) part.alpha = emphasis
        }
    }

    private class NoticeLine(private val binding: ItemAddressNoticeBinding) : Line(binding) {
        override fun bind(item: AddressItem) {
            val notice = binding.root
            val res = notice.resources
            when (item) {
                is AddressItem.NotDerivable -> {
                    // The reason, not a scheme: a pending family's path may be ordinary; what it lacks is an adapter.
                    notice.tone = NoticeTone.Warning
                    notice.text = res.getString(R.string.address_not_derivable, item.spec.title)
                }
                is AddressItem.Declined -> {
                    notice.tone = NoticeTone.Info
                    notice.text = res.getString(item.declined.reason, item.declined.subject)
                }
                else -> error("not a notice: $item")
            }
        }
    }

    private class TextLine(private val binding: ItemAddressTextBinding) : Line(binding) {
        override fun bind(item: AddressItem) {
            binding.root.setText(
                when (item) {
                    is AddressItem.AllHidden ->
                        if (item.accounts) R.string.address_all_hidden_accounts else R.string.address_all_hidden_addresses
                    AddressItem.Footer -> R.string.address_pages_footer
                    else -> error("not a text line: $item")
                },
            )
        }
    }

    private inner class AddLine(private val binding: ItemAddressAddBinding) : Line(binding) {
        private var spec: ChainSpec? = null

        init {
            binding.add.setOnClickListener { spec?.let(onAdd) }
        }

        override fun bind(item: AddressItem) {
            val add = item as AddressItem.AddMore
            spec = add.spec
            binding.add.setText(add.spec.coordinate.addLabel)
            binding.add.isEnabled = !add.generating
        }
    }

    private companion object {
        const val CAPTION = 0
        const val ROW = 1
        const val NOTICE = 2
        const val TEXT = 3
        const val ADD = 4
    }
}

/** The caption of an address's coordinate, [index] read as [coordinate] means it ("#3", "account 3"), isolated as
 * one unit so a right-to-left line neither splits the sign from the number nor turns them round. */
internal fun coordinateCaption(res: Resources, coordinate: Coordinate, index: Int): String =
    ProtocolText.caption(res.getString(coordinate.row, ProtocolText.of(index)))

/** A label's "#RRGGBB" as an opaque colour, or null if malformed. */
internal fun labelColourOf(hex: String): Int? {
    val cleaned = hex.removePrefix("#")
    if (cleaned.length != 6) return null
    val value = cleaned.toIntOrNull(16) ?: return null
    return OPAQUE_ALPHA or value
}

// An opaque-alpha MASK applied to data: the colour is the one the person picked for the label.
private const val OPAQUE_ALPHA = 0xFF shl 24 // A user-chosen colour, not a palette value
