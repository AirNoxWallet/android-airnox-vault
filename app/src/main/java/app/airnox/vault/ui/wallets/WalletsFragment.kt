package app.airnox.vault.ui.wallets

import android.content.DialogInterface
import android.os.Bundle
import android.text.InputFilter
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import androidx.activity.addCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.PopupMenu
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.airnox.vault.R
import app.airnox.vault.databinding.DialogWalletRenameBinding
import app.airnox.vault.databinding.ItemSharedDesktopBinding
import app.airnox.vault.databinding.ItemWalletCardBinding
import app.airnox.vault.databinding.ScreenWalletsBinding
import app.airnox.vault.text.ProtocolText
import app.airnox.vault.ui.address.WalletUnlocker
import app.airnox.vault.ui.components.HelpSheet
import app.airnox.vault.ui.components.HelpTopic
import app.airnox.vault.ui.components.ObscuredTouch
import app.airnox.vault.ui.components.middleTruncate
import app.airnox.vault.ui.components.text
import app.airnox.vault.ui.shell.WorkspaceSeams
import app.airnox.vault.ui.shell.dressFrom
import app.airnox.vault.wallet.WalletNameInput
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/** What the Wallets screen reads and asks of its host: the wallets and who may see them, the wallets the last sync
 * asked for while locked, the lit-tab tap counter, a locked wallet's unlock behind its own prompt, and the two
 * ways off the screen (a new wallet, a wallet's chains). */
interface WalletsSeams {
    val directory: WalletDirectory
    val askedWhileLocked: Flow<Set<String>>
    val popToRootSignal: Flow<Int>

    /** Opens [walletId]'s seed; whether it opened. */
    suspend fun unlock(walletId: String): Boolean

    fun addWallet()

    /** Leaves for [walletId]'s chains. */
    fun openWallet(walletId: String)

    /** Where the host keeps the open question while no Wallets view stands; null: a host that keeps none. */
    val openQuestion: OpenWalletQuestion? get() = null
}

/** The Wallets tab (`screen_wallets.xml`): binds [WalletsController]'s state to the list, the detail and the two
 * questions, and forwards the person's taps to it. */
class WalletsFragment(
    private val seams: WalletsSeams,
    private val workspace: WorkspaceSeams,
    private val pause: suspend (Long) -> Unit = { delay(it) },
) : Fragment(R.layout.screen_wallets) {

    private var controller: WalletsController? = null
    private var questions: Questions? = null
    private var cards: Cards? = null

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val binding = ScreenWalletsBinding.bind(view)
        val controller = WalletsController(
            seams.directory,
            viewLifecycleOwner.lifecycleScope,
            WalletUnlocker { seams.unlock(it) },
            seams.askedWhileLocked,
            seams.popToRootSignal,
            pause,
            restored = savedInstanceState?.savedQuestion(),
            openQuestion = seams.openQuestion,
        ).also { controller = it }
        binding.root.dressFrom(workspace, viewLifecycleOwner)
        val cards = Cards(binding.cards, controller, seams).also { cards = it }
        val questions = Questions(controller).also { questions = it }

        binding.addWallet.setOnClickListener { seams.addWallet() }
        HelpSheet.bind(binding.deleteHelp.root, HelpTopic.WALLET_DELETE)
        binding.deleteWallet.setOnClickListener {
            (controller.current as? WalletsStep.Detail)?.let { controller.askDelete(it.walletId) }
        }
        val back = requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, false) { controller.back() }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                controller.state.collect { state ->
                    back.isEnabled = state.step is WalletsStep.Detail
                    binding.render(state, cards)
                    questions.render(state)
                }
            }
        }
    }

    /** Saves the open question's kind and wallet, which the next view's controller asks again. */
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        controller?.state?.value?.dialog?.let { ask ->
            outState.putString(QUESTION_KIND, if (ask is WalletDialog.Delete) KIND_DELETE else KIND_RENAME)
            outState.putString(QUESTION_WALLET, ask.walletId)
        }
    }

    override fun onDestroyView() {
        // The menu and the dialog go with the view; an unanswered question stays saved and in the host's holder,
        // which a lock clears.
        questions?.close()
        questions = null
        cards?.closeMenu()
        cards = null
        controller = null
        super.onDestroyView()
    }

    private fun Bundle.savedQuestion(): WalletDialog? {
        val id = getString(QUESTION_WALLET) ?: return null
        return when (getString(QUESTION_KIND)) {
            KIND_DELETE -> WalletDialog.Delete(id)
            KIND_RENAME -> WalletDialog.Rename(id)
            else -> null
        }
    }

    private companion object {
        const val QUESTION_KIND = "wallets.question.kind"
        const val QUESTION_WALLET = "wallets.question.wallet"
        const val KIND_DELETE = "delete"
        const val KIND_RENAME = "rename"
    }

    /** The question standing over the step: a dialog per [WalletDialog], built when it opens. */
    private inner class Questions(private val controller: WalletsController) {
        private var shown: WalletDialog? = null
        private var dialog: AlertDialog? = null

        fun render(state: WalletsState) {
            val ask = state.dialog
            if (ask != shown) {
                close()
                val wallet = ask?.let { state.walletById(it.walletId) }
                if (ask != null && wallet != null) {
                    dialog = when (ask) {
                        is WalletDialog.Rename -> rename(wallet)
                        is WalletDialog.Delete -> delete(wallet)
                    }
                    shown = ask
                }
            }
            if (ask is WalletDialog.Delete) dialog?.getButton(DialogInterface.BUTTON_POSITIVE)?.let { answer ->
                val open = DeleteCountdown.unlocked(state.deleteWaitedMs)
                answer.isEnabled = open
                answer.text = if (open) {
                    getString(DeleteCountdown.DELETE)
                } else {
                    getString(DeleteCountdown.DELETE_WAITING, DeleteCountdown.remainingSeconds(state.deleteWaitedMs))
                }
            }
        }

        /** Closes the shown dialog without answering it. */
        fun close() {
            dialog?.setOnDismissListener(null)
            dialog?.dismiss()
            dialog = null
            shown = null
        }

        private fun rename(wallet: ManagedWallet): AlertDialog {
            val builder = MaterialAlertDialogBuilder(requireContext(), R.style.ThemeOverlay_AirNox_MaterialAlertDialog)
            val body = DialogWalletRenameBinding.inflate(LayoutInflater.from(builder.context))
            // A name saved before the limit opens cut to it: what the field shows is what Rename keeps.
            val current = WalletNameInput.cut(wallet.name)
            body.name.filters = arrayOf(InputFilter.LengthFilter(WalletNameInput.MAX_UNITS))
            body.name.setText(current)
            body.name.setSelection(0, current.length)
            body.name.requestFocus()
            val dialog = builder
                .setTitle(R.string.wallets_rename_title)
                .setView(body.root)
                .setPositiveButton(R.string.wallets_rename, null)
                .setNegativeButton(R.string.wallets_cancel, null)
                .setOnDismissListener { controller.dismissDialog() }
                .show()
            val answer = dialog.getButton(DialogInterface.BUTTON_POSITIVE)
            fun offer(name: String) {
                answer.isEnabled = controller.canRenameTo(wallet.id, name)
                val taken = controller.nameTaken(wallet.id, name)
                body.nameField.error = if (taken) getString(R.string.wallet_name_taken) else null
            }
            offer(current)
            answer.setOnClickListener { controller.rename(wallet.id, body.name.text.toString()) }
            body.name.doAfterTextChanged { offer(it.toString()) }
            return dialog
        }

        private fun delete(wallet: ManagedWallet): AlertDialog {
            val dialog = MaterialAlertDialogBuilder(
                requireContext(),
                R.style.ThemeOverlay_AirNox_MaterialAlertDialog_Destructive,
            )
                .setTitle(getString(R.string.wallets_delete_title, wallet.name))
                .setMessage(R.string.wallets_delete_body)
                .setPositiveButton(DeleteCountdown.DELETE, null)
                .setNegativeButton(DeleteCountdown.KEEP, null)
                .setOnDismissListener { controller.dismissDialog() }
                .show()
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener { controller.deleteConfirmed() }
            ObscuredTouch.guard(dialog.getButton(DialogInterface.BUTTON_POSITIVE))
            return dialog
        }
    }
}

private fun ScreenWalletsBinding.render(state: WalletsState, cards: Cards) {
    val wallet = (state.step as? WalletsStep.Detail)?.let { state.walletById(it.walletId) }
    list.isVisible = wallet == null
    deleteRefused.isVisible = state.deleteRefusal != null
    state.deleteRefusal?.let { deleteRefused.text = it.text(root.context.resources) }
    detail.isVisible = wallet != null
    addWallet.isVisible = wallet == null
    root.showBack = wallet != null
    root.title = wallet?.name ?: root.context.getString(R.string.wallets_title)
    cards.render(state)
    if (wallet != null) renderDetail(wallet, state)
}

private fun ScreenWalletsBinding.renderDetail(wallet: ManagedWallet, state: WalletsState) {
    val context = root.context
    walletId.value = wallet.id
    fingerprint.value = wallet.fingerprint
    seedMode.value = wallet.seedMode
    val synced = wallet.canonEpoch > 0 || wallet.bundleVersion > 0
    deviceMeta.value = context.getString(
        if (synced) R.string.wallets_meta_value else R.string.wallets_meta_value_unsynced,
        ProtocolText.of(wallet.canonEpoch.toLong()),
        ProtocolText.of(wallet.bundleVersion.toLong()),
    )

    val sharing = state.sharing
    val holders = (sharing as? Sharing.Loaded)?.desktopsFor(wallet.id)
    sharingLoading.isVisible = sharing is Sharing.Loading
    sharingUnavailable.isVisible = sharing is Sharing.Unavailable
    if (sharing is Sharing.Unavailable) {
        sharingUnavailable.text = context.getString(R.string.wallets_sharing_unavailable, sharing.reason.text(context.resources))
    }
    sharingNone.isVisible = holders != null && holders.isEmpty()
    desktops.isVisible = !holders.isNullOrEmpty()
    if (desktops.tag != holders) {
        desktops.tag = holders
        desktops.removeAllViews()
        holders.orEmpty().forEach { holder ->
            val row = ItemSharedDesktopBinding.inflate(LayoutInflater.from(context), desktops, true)
            row.desktop.value = holder.name.ifBlank { context.getString(R.string.wallets_unnamed_desktop) }
            row.peerId.text = middleTruncate(holder.peerId, head = 8, tail = 8)
        }
    }

    deleteWallet.isEnabled = state.canDelete
    lastWallet.isVisible = !state.canDelete
}

/** The list's cards, one per wallet, kept by wallet id: a card's swipe state belongs to its wallet, so a wallet
 * that goes does not hand its open row to the next. */
private class Cards(
    private val column: LinearLayout,
    private val controller: WalletsController,
    private val seams: WalletsSeams,
) {
    private val rows = LinkedHashMap<String, Card>()
    private var popup: PopupMenu? = null

    fun render(state: WalletsState) {
        val held = state.wallets.map { it.id }.toSet()
        rows.keys.filter { it !in held }.forEach { id -> rows.remove(id)?.let { column.removeView(it.binding.root) } }
        state.wallets.forEachIndexed { index, wallet ->
            val card = rows.getOrPut(wallet.id) { Card(wallet.id) }
            val root = card.binding.root
            if (column.getChildAt(index) !== root) {
                column.removeView(root)
                column.addView(root, index)
            }
            card.bind(wallet, state)
        }
    }

    fun closeMenu() {
        popup?.dismiss()
        popup = null
    }

    private fun showMenu(anchor: View, id: String) {
        closeMenu()
        val shown = PopupMenu(anchor.context, anchor)
        shown.inflate(R.menu.wallet_card)
        // Not offered for the last wallet, and still there: the menu reads the same for every wallet.
        shown.menu.findItem(R.id.wallet_delete).isEnabled = controller.canDelete
        val wallet = controller.state.value.walletById(id)
        shown.menu.findItem(R.id.wallet_lock).isVisible = wallet?.seedOpen == true
        val unlocking = controller.state.value.unlockingId == id
        shown.menu.findItem(R.id.wallet_mark_cold).isVisible = wallet?.cold == false && !unlocking
        shown.menu.findItem(R.id.wallet_mark_hot).isVisible = wallet?.cold == true && !unlocking
        shown.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.wallet_rename -> controller.askRename(id)
                R.id.wallet_delete -> controller.askDelete(id)
                R.id.wallet_info -> controller.open(id)
                R.id.wallet_lock -> controller.lock(id)
                R.id.wallet_mark_cold -> controller.markCold(id, true)
                R.id.wallet_mark_hot -> controller.markCold(id, false)
            }
            true
        }
        shown.setOnDismissListener { if (popup === it) popup = null }
        popup = shown
        shown.show()
    }

    private inner class Card(private val id: String) {
        val binding = ItemWalletCardBinding.inflate(LayoutInflater.from(column.context), column, false)
        private var actions = emptyList<Int>()

        init {
            // The row clips to its outline, so the actions under the card take its corners; a layout cannot ask
            // for that below API 31.
            binding.root.clipToOutline = true
            // A tap on an open row only shuts it; the row keeps that tap from the card.
            binding.card.setOnClickListener { seams.openWallet(id) }
            binding.card.setOnLongClickListener { showMenu(it, id); true }
            binding.revealRename.setOnClickListener { binding.root.shut(); controller.askRename(id) }
            binding.revealDelete.setOnClickListener { binding.root.shut(); controller.askDelete(id) }
            binding.unlock.setOnClickListener { controller.unlock(id) }
        }

        fun bind(wallet: ManagedWallet, state: WalletsState) {
            val context = binding.root.context
            binding.name.text = wallet.name
            binding.identity.text =
                context.getString(R.string.wallets_row_identity, ProtocolText.of(wallet.fingerprint), wallet.seedMode)
            binding.keyMark.isVisible = wallet.seedOpen
            binding.lockMark.isVisible = !wallet.seedOpen
            binding.coldBadge.isVisible = wallet.cold
            binding.locked.isVisible = !wallet.seedOpen
            val asked = wallet.id in state.askedWhileLocked
            binding.rowLocked.isVisible = !asked
            binding.rowAskedLocked.isVisible = asked
            val unlocking = state.unlockingId == wallet.id
            binding.unlock.isEnabled = !unlocking
            binding.unlock.setText(if (unlocking) R.string.wallets_unlocking else R.string.wallets_unlock)
            binding.revealDelete.isEnabled = state.canDelete
            describe(wallet.name, state.canDelete)
        }

        /** What a screen reader offers on the card: open, the menu, and the menu's entries as actions of their own. */
        private fun describe(name: String, canDelete: Boolean) {
            val card = binding.card
            val context = card.context
            ViewCompat.replaceAccessibilityAction(
                card, AccessibilityActionCompat.ACTION_CLICK, context.getString(R.string.wallets_open, name), null,
            )
            ViewCompat.replaceAccessibilityAction(
                card, AccessibilityActionCompat.ACTION_LONG_CLICK, context.getString(R.string.wallets_actions_for, name),
                null,
            )
            actions.forEach { ViewCompat.removeAccessibilityAction(card, it) }
            actions = listOfNotNull(
                ViewCompat.addAccessibilityAction(card, context.getString(R.string.wallets_rename)) { _, _ ->
                    controller.askRename(id)
                    true
                },
                if (canDelete) {
                    ViewCompat.addAccessibilityAction(card, context.getString(DeleteCountdown.DELETE)) { _, _ ->
                        controller.askDelete(id)
                        true
                    }
                } else {
                    null
                },
                ViewCompat.addAccessibilityAction(card, context.getString(R.string.wallets_info)) { _, _ ->
                    controller.open(id)
                    true
                },
            )
        }
    }
}
