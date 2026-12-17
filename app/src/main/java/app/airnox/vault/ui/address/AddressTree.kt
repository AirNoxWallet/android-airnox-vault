package app.airnox.vault.ui.address

/** One line of a chain's address tree (`screen_address_list.xml`'s list), in the order the screen shows them. */
sealed interface AddressItem {
    val id: String

    /** A family this device cannot derive: the reason, and nothing else. */
    data class NotDerivable(val spec: ChainSpec) : AddressItem {
        override val id: String get() = "pending"
    }

    /** What the branch's rows enumerate: its path for the BIP families, "accounts" for SLIP-10. */
    data class Caption(val spec: ChainSpec, val branch: AddressBranch) : AddressItem {
        override val id: String get() = "caption|${branch.name}"
    }

    data class Row(
        val spec: ChainSpec,
        val branch: AddressBranch,
        val entry: AddressEntry,
        val labelName: String?,
        val labelColor: String?,
    ) : AddressItem {
        override val id: String get() = "row|${entry.urn}"
    }

    /** The device's refusal for the branch, beside whatever page it already gave. */
    data class Declined(val branch: AddressBranch, val declined: DerivedPage.Declined) : AddressItem {
        override val id: String get() = "declined|${branch.name}"
    }

    /** Every row of the branch is hidden and filtered out; [accounts] names what the rows are. */
    data class AllHidden(val branch: AddressBranch, val accounts: Boolean) : AddressItem {
        override val id: String get() = "hidden|${branch.name}"
    }

    /** "+ Receiving address" / "+ Account", off while one is deriving. */
    data class AddMore(val spec: ChainSpec, val generating: Boolean) : AddressItem {
        override val id: String get() = "add"
    }

    data object Footer : AddressItem {
        override val id: String get() = "footer"
    }
}

/** The address tree of [spec] as [state] holds it, filtered by [showHidden]. */
fun addressItems(state: AddressState, spec: ChainSpec, showHidden: Boolean): List<AddressItem> {
    if (!spec.derivable) return listOf(AddressItem.NotDerivable(spec))
    val branches = if (spec.hasChange) listOf(AddressBranch.EXTERNAL, AddressBranch.CHANGE) else listOf(AddressBranch.EXTERNAL)
    return buildList {
        branches.forEach { branch ->
            val rows = state.addressesFor(spec, branch, showHidden)
            add(AddressItem.Caption(spec, branch))
            rows.forEach { entry ->
                add(AddressItem.Row(spec, branch, entry, state.labelName(entry.labelId), state.labelColor(entry.labelId)))
            }
            state.declinedIn(spec, branch)?.let { add(AddressItem.Declined(branch, it)) }
            if (state.allHiddenIn(spec, branch, showHidden)) {
                add(AddressItem.AllHidden(branch, accounts = spec.coordinate == Coordinate.ACCOUNT))
            }
            // A declined or failed page leaves nothing to extend, and a button that answers a tap with nothing reads
            // as a broken device.
            if (branch == AddressBranch.EXTERNAL && rows.isNotEmpty()) add(AddressItem.AddMore(spec, state.isGenerating(spec)))
        }
        add(AddressItem.Footer)
    }
}
