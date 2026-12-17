package app.airnox.vault.ui.components

import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.util.AttributeSet
import android.view.ActionMode
import android.view.ContextMenu
import android.view.InputDevice
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.view.textclassifier.TextClassifier

/** The input a recovery phrase, a seed or a passphrase is typed into. Copy, cut, share and text apps are refused
 * on every route; nothing is dragged out, saved, autofilled, captured or learned by the keyboard. */
class SecretEditText @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = androidx.appcompat.R.attr.editTextStyle,
) : UnfilledEditText(context, attrs, defStyleAttr) {

    /** Called after the cursor or the selection moved, which a text watcher does not hear. */
    var onCursorMoved: (() -> Unit)? = null

    private var pressedOnSelection = false

    init {
        // Raw: the plain setter would also mask the text and change its typeface. A password to the keyboard and to
        // the platform (no learning, no suggestions, no handwriting, no words for an assistant), masked or not.
        setRawInputType(
            (inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE) or InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_VARIATION_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
        )
        // No full-screen editor either: it would show the text in the keyboard's window, with that window's menu.
        imeOptions = imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or
            EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        isSaveEnabled = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        }
        setTextClassifier(TextClassifier.NO_OP)
        customSelectionActionModeCallback = PasteAndSelectAll
        customInsertionActionModeCallback = PasteAndSelectAll
    }

    /** Where the text menu, the keyboard's own Copy and Paste, the Ctrl shortcuts, the Copy and Cut keys and the
     * accessibility actions all end. */
    override fun onTextContextMenuItem(id: Int): Boolean = when (id) {
        android.R.id.paste, android.R.id.pasteAsPlainText -> {
            pasteText()
            true
        }
        android.R.id.selectAll, android.R.id.undo, android.R.id.redo -> super.onTextContextMenuItem(id)
        else -> true
    }

    // Plain, so no styling comes in with the words. A clip with no text (a picture, a file) is neither pasted, which
    // would write its address into the field, nor cleared.
    private fun pasteText() {
        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
        val clip = clipboard.primaryClip ?: return
        if ((0 until clip.itemCount).none { clip.getItemAt(it).text != null }) return
        super.onTextContextMenuItem(android.R.id.pasteAsPlainText)
        clipboard.clearPrimaryClip()
    }

    // The menu of a mouse's second button, which no action mode callback sees.
    override fun onCreateContextMenu(menu: ContextMenu) {
        super.onCreateContextMenu(menu)
        keepPasteAndSelectAll(menu)
    }

    // The platform's editor starts a global drag when a long press lands inside the selection. With the selection
    // gone first, the press selects the word under it instead, as on unselected text.
    override fun performLongClick(): Boolean {
        dropSelection()
        return super.performLongClick()
    }

    // The same drag by a mouse: a press inside a selection that then moves. Dropped at the move, so that a click or a
    // second-button press keeps the selection, and the move selects afresh.
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.isFromSource(InputDevice.SOURCE_MOUSE)) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> pressedOnSelection = hasSelection()
                MotionEvent.ACTION_MOVE -> if (pressedOnSelection && event.isButtonPressed(MotionEvent.BUTTON_PRIMARY)) {
                    pressedOnSelection = false
                    dropSelection()
                }
            }
        }
        return super.dispatchTouchEvent(event)
    }

    private fun dropSelection() {
        if (hasSelection()) setSelection(selectionEnd)
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.actionList.filter { takesTextOut(it.id) }.forEach(info::removeAction)
    }

    // Refused as well as not offered: a service may ask for an action the node never listed.
    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean =
        !takesTextOut(action) && super.performAccessibilityAction(action, arguments)

    override fun onSelectionChanged(selStart: Int, selEnd: Int) {
        super.onSelectionChanged(selStart, selEnd)
        onCursorMoved?.invoke()
    }

    private object PasteAndSelectAll : ActionMode.Callback {
        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
            keepPasteAndSelectAll(menu)
            return true
        }

        // Again: the platform adds the text apps after the create callback, and refreshes its own items before this.
        override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
            keepPasteAndSelectAll(menu)
            return true
        }

        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean = false

        override fun onDestroyActionMode(mode: ActionMode) = Unit
    }

    private companion object {
        private val KEPT = setOf(android.R.id.paste, android.R.id.selectAll)

        /** The ids TextView numbers its own accessibility actions in: Share, each text app, each assistant's offer. */
        private val TEXT_VIEW_ACTIONS = 0x10000000..0x1FFFFFFF

        private fun takesTextOut(action: Int): Boolean = action == AccessibilityNodeInfo.ACTION_COPY ||
            action == AccessibilityNodeInfo.ACTION_CUT || action in TEXT_VIEW_ACTIONS

        /** Leaves Paste and Select all in [menu], by id, so an item a platform version adds goes too. */
        fun keepPasteAndSelectAll(menu: Menu) {
            (0 until menu.size()).map { menu.getItem(it).itemId }.filterNot(KEPT::contains).forEach(menu::removeItem)
        }
    }
}
