package app.airnox.vault.ui.address

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.CompoundButton
import androidx.activity.addCallback
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleCoroutineScope
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.airnox.vault.R
import app.airnox.vault.chain.HumanHashInput
import app.airnox.vault.databinding.ItemAddressChainBinding
import app.airnox.vault.databinding.ItemAddressChainKeyBinding
import app.airnox.vault.databinding.ScreenAddressBinding
import app.airnox.vault.databinding.ScreenAddressChainsBinding
import app.airnox.vault.databinding.ScreenAddressDetailBinding
import app.airnox.vault.databinding.ScreenAddressListBinding
import app.airnox.vault.databinding.ScreenAddressMasterKeyBinding
import app.airnox.vault.databinding.ScreenAddressVerifyBinding
import app.airnox.vault.text.ProtocolText
import app.airnox.vault.transport.QrBacking
import app.airnox.vault.ui.components.ClickLabel
import app.airnox.vault.ui.components.HelpTopic
import app.airnox.vault.ui.components.brandedLevelOf
import app.airnox.vault.ui.session.DeviceSignRequest
import app.airnox.vault.ui.shell.WorkspaceSeams
import app.airnox.vault.ui.shell.dressFrom
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** What the address section reads and asks of its host: the wallets and their derivation, the stored filter, the
 * QR field's brightness, a wallet's unlock and the way back. */
interface AddressSeams {
    val catalog: WalletCatalog
    val walletId: String?
    val changes: Flow<Unit>
    val showHidden: Flow<Boolean>
    suspend fun setShowHidden(shown: Boolean)
    val qrBacking: Flow<QrBacking>

    /** Opens [walletId]'s seed; whether it opened. */
    suspend fun unlock(walletId: String): Boolean

    fun back()
}

/** The address section (`screen_address.xml`): binds [AddressController]'s state to its five frames (a wallet's
 * chains, a chain's addresses, the master key, an address's detail, its local verify), one shown at a time, and
 * forwards the person's taps to it. */
class AddressFragment(
    private val seams: AddressSeams,
    private val workspace: WorkspaceSeams,
) : Fragment(R.layout.screen_address) {

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val binding = ScreenAddressBinding.bind(view)
        val scope = viewLifecycleOwner.lifecycleScope
        val controller = AddressController(seams.catalog, scope, seams.walletId, seams.changes) { seams.unlock(it) }
        listOf(binding.chains.root, binding.addresses.root, binding.masterKey.root, binding.detail.root, binding.verify.root)
            .forEach { it.dressFrom(workspace, viewLifecycleOwner) }

        val chains = ChainsFrame(binding.chains, controller)
        val list = ListFrame(binding.addresses, controller, seams, scope)
        val masterKey = MasterKeyFrame(binding.masterKey)
        val detail = DetailFrame(binding.detail, controller)
        val verify = VerifyFrame(binding.verify)

        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner) {
            if (controller.canGoBack) controller.back() else seams.back()
        }
        scope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { seams.qrBacking.collect { detail.backing(it) } }
                combine(controller.state, seams.showHidden) { state, showHidden -> state to showHidden }
                    .collect { (state, showHidden) ->
                        val step = state.step
                        binding.chains.root.isVisible = step == AddressStep.Chains
                        binding.addresses.root.isVisible = step is AddressStep.Addresses
                        binding.masterKey.root.isVisible = step == AddressStep.MasterKey
                        binding.detail.root.isVisible = step is AddressStep.Detail
                        binding.verify.root.isVisible = step is AddressStep.Verify
                        when (step) {
                            AddressStep.Chains -> chains.render(state)
                            is AddressStep.Addresses -> list.render(state, step.spec, showHidden)
                            AddressStep.MasterKey -> masterKey.render(state.tree)
                            is AddressStep.Detail -> detail.render(state, step)
                            is AddressStep.Verify -> verify.render(state, step)
                        }
                    }
            }
        }
    }
}

/** A wallet's chains: the locked notice and its Unlock, the master key's row, one row per network. */
private class ChainsFrame(private val binding: ScreenAddressChainsBinding, private val controller: AddressController) {
    private val res = binding.root.resources
    private var rows: Map<String, ItemAddressChainBinding> = emptyMap()

    init {
        binding.unlock.setOnClickListener { controller.requestUnlockActive() }
        binding.masterKeyRow.setOnClickListener { controller.openMasterKey() }
        binding.masterKeyRow.accessibilityDelegate =
            ClickLabel(Button::class.java.name) { res.getString(R.string.address_open_master_key) }
    }

    fun render(state: AddressState) {
        val tree = state.tree
        binding.root.title = tree.walletName
        // The counts still show while locked: they come from the metadata store, not from the seed.
        binding.locked.isVisible = !state.unlocked
        binding.unlock.isEnabled = !state.unlocking
        binding.unlock.setText(if (state.unlocking) R.string.address_chains_unlocking else R.string.address_chains_unlock)
        binding.masterKeyName.text = res.getString(R.string.address_master_key_row, tree.walletName)
        binding.masterKeyIdentity.text = res.getString(
            R.string.address_master_key_identity,
            ProtocolText.of(tree.fingerprint),
            ProtocolText.of(tree.walletId),
        )
        if (rows.keys.toList() != tree.chains.map { it.key }) rows = inflateRows(tree.chains)
        tree.chains.forEach { spec -> bindRow(rows.getValue(spec.key), spec, state.countFor(spec), state.countFailed(spec)) }
    }

    private fun inflateRows(chains: List<ChainSpec>): Map<String, ItemAddressChainBinding> {
        val column = binding.networks
        column.removeAllViews()
        val inflater = LayoutInflater.from(column.context)
        return chains.associate { spec ->
            val row = ItemAddressChainBinding.inflate(inflater, column, true)
            row.root.setOnClickListener { controller.openChain(spec) }
            row.root.accessibilityDelegate =
                ClickLabel(Button::class.java.name) { res.getString(R.string.address_chains_open, spec.title) }
            spec.key to row
        }
    }

    // Null is "still counting", never zero: "no addresses here" is a claim, "not read yet" a different fact.
    private fun bindRow(row: ItemAddressChainBinding, spec: ChainSpec, count: Int?, failed: Boolean) {
        row.badge.ticker = spec.ticker
        row.title.text = spec.title
        row.pending.isVisible = !spec.derivable
        row.count.isVisible = spec.derivable
        row.count.text = when {
            count != null -> res.getQuantityString(R.plurals.address_chains_count, count, count)
            failed -> res.getString(R.string.address_chains_uncounted)
            else -> res.getString(R.string.address_chains_counting)
        }
    }
}

/** One chain's addresses: the hidden-address filter over the address tree. */
private class ListFrame(
    private val binding: ScreenAddressListBinding,
    controller: AddressController,
    private val seams: AddressSeams,
    private val scope: LifecycleCoroutineScope,
) {
    private val adapter = AddressTreeAdapter(controller::openDetail, controller::generateNextReceiving)
    private val filter = CompoundButton.OnCheckedChangeListener { _, shown -> scope.launch { seams.setShowHidden(shown) } }

    init {
        binding.tree.adapter = adapter
        binding.showHidden.setOnCheckedChangeListener(filter)
    }

    fun render(state: AddressState, spec: ChainSpec, showHidden: Boolean) {
        binding.root.title = spec.title
        binding.showHidden.isVisible = state.hasHidden
        binding.showHidden.setCheckedQuietly(showHidden, filter)
        adapter.submitList(addressItems(state, spec, showHidden))
    }
}

/** The master key: the wallet's identity, then why no key is shown for each network. */
private class MasterKeyFrame(private val binding: ScreenAddressMasterKeyBinding) {
    private val res = binding.root.resources
    private var shownChains: List<ChainSpec>? = null

    init {
        binding.root.helpTopic = HelpTopic.MASTER_KEY
    }

    fun render(tree: WalletTree) {
        binding.wallet.value = tree.walletName
        binding.fingerprint.value = tree.fingerprint
        binding.walletId.value = tree.walletId
        if (shownChains == tree.chains) return
        shownChains = tree.chains
        val column = binding.chainKeys
        column.removeAllViews()
        val inflater = LayoutInflater.from(column.context)
        tree.chains.forEach { spec ->
            val row = ItemAddressChainKeyBinding.inflate(inflater, column, true)
            // Only the BIP families have an account level a key could be quoted at; a SLIP-10 family's page IS its
            // accounts, so naming a `<prefix>/0'` there would invent a level that does not exist.
            row.caption.text = when {
                !spec.derivable -> res.getString(R.string.address_chain_caption_pending, spec.title, spec.chain.key())
                spec.coordinate == Coordinate.ACCOUNT ->
                    res.getString(R.string.address_chain_caption_accounts, spec.title, ProtocolText.of(spec.pathPrefix))
                else -> res.getString(R.string.address_chain_caption_account_level, spec.title, ProtocolText.of(spec.accountPath))
            }
            row.noKey.isVisible = spec.derivable
            row.notBatched.isVisible = !spec.derivable
            row.noKey.text = res.getString(R.string.address_no_account_key, spec.title)
            row.notBatched.text = res.getString(R.string.address_not_batched, spec.title)
        }
    }
}

/** An address's detail. The QR symbol is opened from the header's control only; it is encoded when it opens and
 * wiped when it goes. The label field is refilled only when another address or another label comes in, so the
 * person's typing is not taken from under them. */
private class DetailFrame(private val binding: ScreenAddressDetailBinding, private val controller: AddressController) {
    private val res = binding.root.resources
    private var shown: AddressStep.Detail? = null
    private var labelOf: Pair<String, String?>? = null
    private var qrText: String? = null
    private val hidden = CompoundButton.OnCheckedChangeListener { _, value ->
        shown?.let { controller.setHidden(it.spec, it.branch, it.entry, value) }
    }

    init {
        binding.qrToggle.setOnClickListener { controller.toggleQr() }
        binding.hideQr.setOnClickListener { controller.hideQr() }
        binding.saveLabel.setOnClickListener {
            shown?.let { controller.setLabel(it.spec, it.branch, it.entry, binding.labelField.text.toString()) }
        }
        binding.hidden.setOnCheckedChangeListener(hidden)
        binding.verifyOnDevice.setOnClickListener { shown?.let { controller.verify(it.spec, it.branch, it.entry) } }
        binding.labelField.doAfterTextChanged { offerSave() }
    }

    fun backing(backing: QrBacking) {
        binding.qr.level = brandedLevelOf(backing)
    }

    fun render(state: AddressState, step: AddressStep.Detail) {
        shown = step
        val spec = step.spec
        val entry = step.entry
        binding.header.badge.ticker = spec.ticker
        binding.header.network.text = spec.title
        // "Receiving · #3" for the BIP chains; just "account 3" where there is no branch level.
        binding.header.coordinate.text = when (spec.coordinate) {
            Coordinate.ADDRESS_INDEX -> res.getString(
                R.string.address_detail_branch_index,
                res.getString(step.branch.label),
                coordinateCaption(res, spec.coordinate, entry.index),
            )
            Coordinate.ACCOUNT -> coordinateCaption(res, spec.coordinate, entry.index)
        }
        binding.address.address = entry.encoded
        binding.address.picture = HumanHashInput.of(spec.chain.network, entry.encoded)
        showQr(if (state.qrShown) entry.encoded else null)
        binding.path.value = entry.path
        binding.publicKey.isVisible = entry.pubkey != null
        binding.publicKey.value = entry.pubkey.orEmpty()
        binding.contract.isVisible = entry.walletVersion != null
        binding.contract.value = entry.walletVersion?.let { DeviceSignRequest.contractLabel(it) }.orEmpty()
        binding.urn.value = entry.urn
        binding.cold.isVisible = entry.cold
        val label = entry.urn to entry.labelId
        if (label != labelOf) {
            labelOf = label
            binding.labelField.setText(state.labelName(entry.labelId).orEmpty())
        }
        binding.hidden.setCheckedQuietly(entry.hidden, hidden)
        offerSave()
    }

    // One state for the header's control and the symbol, so the two cannot disagree.
    private fun showQr(text: String?) {
        binding.qrToggle.isSelected = text != null
        binding.qrToggle.contentDescription = res.getString(if (text != null) R.string.address_hide_qr else R.string.address_show_qr)
        binding.qrBlock.isVisible = text != null
        if (text == qrText) return
        qrText = text
        if (text != null) binding.qr.setText(text) else binding.qr.clear()
    }

    private fun offerSave() {
        val blank = binding.labelField.text.isNullOrBlank()
        binding.saveLabel.setText(if (blank) R.string.address_label_clear else R.string.address_label_save)
        binding.saveLabel.isEnabled = !blank || shown?.entry?.labelId != null
    }
}

/** The local verify: the address derived again here, for the person to compare with the desktop's. */
private class VerifyFrame(private val binding: ScreenAddressVerifyBinding) {
    private val res = binding.root.resources

    fun render(state: AddressState, step: AddressStep.Verify) {
        val spec = step.spec
        val entry = step.entry
        binding.header.badge.ticker = spec.ticker
        binding.header.network.text = spec.title
        binding.header.coordinate.text = spec.chain.key()
        // A branch is a PATH LEVEL, and an all-hardened family has none: naming one on the screen whose job is
        // attestation would assert a segment the path below plainly does not carry.
        val indexed = spec.coordinate == Coordinate.ADDRESS_INDEX
        binding.branch.isVisible = indexed
        binding.index.isVisible = indexed
        binding.account.isVisible = !indexed
        binding.branch.value = res.getString(step.branch.label)
        binding.index.value = entry.index.toString()
        binding.account.value = entry.index.toString()
        binding.verifyPath.value = entry.path
        binding.verifyAddress.address = entry.encoded
        binding.verifyAddress.picture = HumanHashInput.of(spec.chain.network, entry.encoded)
        binding.verifyPublicKey.isVisible = entry.pubkey != null
        binding.verifyPublicKey.value = entry.pubkey.orEmpty()
        binding.verifyContract.isVisible = entry.walletVersion != null
        binding.verifyContract.value = entry.walletVersion?.let { DeviceSignRequest.contractLabel(it) }.orEmpty()
        val label = state.labelName(entry.labelId)
        binding.labelRow.isVisible = label != null
        binding.labelRow.value = label.orEmpty()
        binding.verifyCold.isVisible = entry.cold
        binding.verifyUrn.value = entry.urn
    }
}

/** Sets the check without telling [listener], which stays attached. */
private fun CompoundButton.setCheckedQuietly(checked: Boolean, listener: CompoundButton.OnCheckedChangeListener) {
    if (isChecked == checked) return
    setOnCheckedChangeListener(null)
    isChecked = checked
    setOnCheckedChangeListener(listener)
}
