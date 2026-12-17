package app.airnox.vault.ui.shell

import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.annotation.IdRes
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import app.airnox.vault.R
import app.airnox.vault.ui.components.NoticeView
import app.airnox.vault.ui.components.ScaffoldFrame
import app.airnox.vault.ui.components.ScaffoldSlot
import com.google.android.material.bottomnavigation.BottomNavigationView

/** What the host gives a workspace screen's frame (the views' [WorkspaceChrome]): the tab shown ([selectedTab],
 * null on a screen no tab owns, so none is lit), where a tab tap goes, and what the burger opens ([onOpenMenu],
 * the host's navigation drawer, given the burger so focus can come back to it). */
class ShellChrome(
    val selectedTab: WorkspaceTab?,
    val onSelectTab: (WorkspaceTab) -> Unit,
    val onOpenMenu: (View) -> Unit,
)

/** The workspace's frame (WorkspaceScaffold): the header row with the burger, the device's one-word status under
 * it, the scrolling body under one notice per [lockedWallets] name, an optional floating control
 * (`app:layout_slot="fab"`), an optional pinned footer, and the bottom bar. Main thread only. */
class WorkspaceScaffoldLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : ScaffoldFrame(context, attrs, R.style.Widget_AirNox_WorkspaceScaffold, R.layout.view_workspace_scaffold) {

    private val body: ViewGroup = findViewById(R.id.scaffold_body)
    private val list: ViewGroup = findViewById(R.id.scaffold_list)
    private val scroll: View = findViewById(R.id.scaffold_scroll)
    private val footer: ViewGroup = findViewById(R.id.scaffold_footer)
    private val fab: ViewGroup = findViewById(R.id.scaffold_fab)
    private val actions: ViewGroup = findViewById(R.id.top_bar_actions)
    private val column: View = findViewById(R.id.workspace_column)
    private val burger: View = findViewById(R.id.top_bar_menu)
    private val status: TextView = findViewById(R.id.top_bar_status)
    private val divider: View = findViewById(R.id.bottom_bar_divider)
    private val bar: BottomNavigationView = findViewById(R.id.bottom_bar)
    private val notices: ViewGroup = findViewById(R.id.workspace_notices)
    private val columnStart = column.paddingStart
    private val columnEnd = column.paddingEnd
    private var statusTop = 0
    private var sideLeft = 0
    private var sideRight = 0
    private var navBottom = 0
    private var imeBottom = 0

    /** The host's chrome; null draws no burger, no status and no bar. */
    var chrome: ShellChrome? = null
        set(value) {
            field = value
            render()
        }

    /** The word under the title while [chrome] is set. */
    var deviceStatus: DeviceStatus = DeviceStatus.IDLE
        set(value) {
            field = value
            status.setText(value.label)
        }

    /** The wallets the last sync could not send because their seed was not open here, by name, in order. */
    var lockedWallets: List<String> = emptyList()
        set(value) {
            if (field == value) return
            field = value
            notices.removeAllViews()
            val inflater = LayoutInflater.from(context)
            value.forEach { name ->
                val notice = inflater.inflate(R.layout.item_locked_wallet_notice, notices, false) as NoticeView
                notice.text = context.getString(R.string.shell_locked_not_sent, name)
                notices.addView(notice)
            }
            render()
        }

    init {
        val a = context.obtainStyledAttributes(attrs, R.styleable.WorkspaceScaffoldLayout)
        try {
            title = a.getText(R.styleable.WorkspaceScaffoldLayout_android_title) ?: ""
            showBack = a.getBoolean(R.styleable.WorkspaceScaffoldLayout_showBack, false)
        } finally {
            a.recycle()
        }
        status.setText(deviceStatus.label)
        ViewCompat.setStateDescription(status, context.getString(R.string.shell_device_status))
        burger.setOnClickListener { chrome?.onOpenMenu?.invoke(burger) }
        // The bar never selects on its own: the host owns the tab, and answers with a new chrome.
        bar.setOnItemSelectedListener { item ->
            chrome?.onSelectTab?.invoke(tabOf(item.itemId))
            false
        }
        bar.setOnItemReselectedListener { item -> chrome?.onSelectTab?.invoke(tabOf(item.itemId)) }
        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            val sides = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            sideLeft = sides.left
            sideRight = sides.right
            statusTop = insets.getInsets(WindowInsetsCompat.Type.statusBars()).top
            navBottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            imeBottom = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            applyInsets()
            WindowInsetsCompat.CONSUMED
        }
        if (isInEditMode) chrome = ShellChrome(WorkspaceTab.WALLETS, {}, {})
    }

    override fun containerFor(slot: ScaffoldSlot): ViewGroup = when (slot) {
        ScaffoldSlot.BODY -> body
        ScaffoldSlot.FOOTER -> footer
        ScaffoldSlot.ACTIONS -> actions
        ScaffoldSlot.FAB -> fab
        ScaffoldSlot.LIST -> list
    }

    // A frame with a list child is a list frame: the list takes the scroll's place, and the notices stand above it.
    override fun onSlotFilled(slot: ScaffoldSlot) {
        if (slot != ScaffoldSlot.LIST || scroll.visibility == View.GONE) return
        scroll.visibility = View.GONE
        (notices.parent as ViewGroup).removeView(notices)
        list.addView(notices, 0)
    }

    private fun render() {
        val chrome = chrome
        val shown = if (chrome != null) View.VISIBLE else View.GONE
        status.visibility = shown
        divider.visibility = shown
        bar.visibility = shown
        notices.visibility = if (chrome != null && lockedWallets.isNotEmpty()) View.VISIBLE else View.GONE
        burger.visibility = shown
        // An exclusive group checks the item it is asked to UNcheck, so the lit tab is set with the group open.
        val tabs = bar.menu
        tabs.setGroupCheckable(0, true, false)
        WorkspaceTab.entries.forEach { tab -> tabs.findItem(tab.menuId).isChecked = tab == chrome?.selectedTab }
        tabs.setGroupCheckable(0, true, true)
        applyInsets()
    }

    // The column takes the side insets, so the bar spans the width under them. The keyboard covers the navigation
    // bar: the frame takes the keyboard, and the navigation bar's height goes to the bar if there is one, else to
    // the frame, so a footer never sits under the system navigation.
    private fun applyInsets() {
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        column.setPaddingRelative(
            columnStart + if (rtl) sideRight else sideLeft,
            column.paddingTop,
            columnEnd + if (rtl) sideLeft else sideRight,
            column.paddingBottom,
        )
        val uncovered = maxOf(0, navBottom - imeBottom)
        val dressed = chrome != null
        bar.updatePadding(left = sideLeft, right = sideRight, bottom = if (dressed) uncovered else 0)
        padBy(0, statusTop, 0, imeBottom + if (dressed) 0 else uncovered)
    }
}

/** The bottom bar's item for this tab (`res/menu/workspace_tabs.xml`). */
@get:IdRes
val WorkspaceTab.menuId: Int
    get() = when (this) {
        WorkspaceTab.WALLETS -> R.id.tab_wallets
        WorkspaceTab.SCAN -> R.id.tab_scan
        WorkspaceTab.DEVICES -> R.id.tab_devices
    }

internal fun tabOf(@IdRes id: Int): WorkspaceTab = WorkspaceTab.entries.first { it.menuId == id }
