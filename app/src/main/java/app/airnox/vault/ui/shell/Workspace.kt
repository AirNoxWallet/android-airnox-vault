package app.airnox.vault.ui.shell

import android.view.LayoutInflater
import android.view.View
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.viewinterop.AndroidView
import app.airnox.vault.R
import app.airnox.vault.device.LockedWalletAsks
import app.airnox.vault.ui.components.HelpTopic
import app.airnox.vault.ui.components.HintCard
import app.airnox.vault.ui.components.NoticeTone
import app.airnox.vault.ui.components.helpControl
import app.airnox.vault.ui.theme.Alpha
import app.airnox.vault.ui.theme.Dimens
import app.airnox.vault.ui.theme.AirNoxTheme
import app.airnox.vault.wallet.WalletSession
import app.airnox.vault.wallet.WalletStore

/** The three places the workspace is entered from the bottom bar. Wallets is the root the app opens on: this is an
 * address manager as much as it is a signer, and the wallet is what everything else hangs off. */
enum class WorkspaceTab(@StringRes val label: Int, @DrawableRes val icon: Int) {
    WALLETS(R.string.shell_tab_wallets, R.drawable.ic_wallet),
    SCAN(R.string.shell_tab_scan, R.drawable.ic_tab_scan),
    DEVICES(R.string.shell_tab_devices, R.drawable.ic_desktop),
}

/** What every workspace screen needs from the host, provided ONCE around the navigation instead of threaded
 * through each screen as four more parameters. */
@Immutable
data class WorkspaceChrome(
    val selectedTab: WorkspaceTab?,
    val onSelectTab: (WorkspaceTab) -> Unit,
    val onOpenMenu: (View) -> Unit,
    @StringRes val stallNotice: Int? = null,
)

/** THE DEVICE STATUS IS DELIBERATELY NOT IN HERE. */

/** Null outside the workspace — on a lock screen, in onboarding, on a device-operation screen, and in a test that
 * composes one screen on its own. [WorkspaceScaffold] then draws no bar and no status, which is what those callers
 * want: a screen that asks for a signature must not offer a way to navigate away from it. */
val LocalWorkspaceChrome = staticCompositionLocalOf<WorkspaceChrome?> { null }

/** The workspace's screen frame: the shared header ([ShellTopBar]) over a scrolling body, an optional pinned
 * footer, and the bottom navigation. */
@Composable
fun WorkspaceScaffold(
    title: String,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    help: HelpTopic? = null,
    actions: (@Composable RowScope.() -> Unit)? = null,
    footer: (@Composable ColumnScope.() -> Unit)? = null,
    // A control that FLOATS over the body, bottom-end, above the bottom bar — the one thing a scrolling
    // list cannot express with a footer, because a footer that held it would shrink the list by its height
    // on every screen that has one. Null on every screen that does not.
    fab: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val chrome = LocalWorkspaceChrome.current
    Surface(color = AirNoxTheme.colors.screen, modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .imePadding(),
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    // The bottom bar takes its own inset, but the body still needs the HORIZONTAL one: a
                    // side navigation bar or a display cutout would otherwise sit over the content. Latent
                    // while the app is portrait-locked, and cheap to keep honest.
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                    .padding(horizontal = Dimens.screenPadding),
            ) {
                ShellTopBar(
                    title = title,
                    // Only a workspace screen has a device to report on; a screen with no chrome is a
                    // device operation or a lock gate, and neither has a bar to put it in.
                    showStatus = chrome != null,
                    onOpenMenu = chrome?.onOpenMenu,
                    onBack = onBack,
                    help = help,
                    actions = actions,
                )
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(Dimens.contentGap),
                    ) {
                        if (chrome != null) LockedWalletsNotice()
                        chrome?.stallNotice?.let { HintCard(stringResource(it)) }
                        content()
                    }
                    if (fab != null) {
                        Box(Modifier.align(Alignment.BottomEnd).padding(bottom = Dimens.fabInset)) { fab() }
                    }
                }
                if (footer != null) {
                    Column(Modifier.fillMaxWidth().padding(top = Dimens.footerPaddingTop, bottom = Dimens.footerPaddingBottom)) { footer() }
                }
            }
            if (chrome != null) {
                ShellBottomBar(chrome.selectedTab, chrome.onSelectTab)
            } else {
                // No bar to take the gesture inset, so the frame takes it — otherwise a footer button would
                // sit under the system navigation.
                Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
            }
        }
    }
}

/** Title large on the left, the device's one-word status small underneath it on the right, the burger that opens
 * the host's navigation drawer on the right of the title. */
/** The wallets the last sync could not send because their seed is not open on this phone ([LockedWalletAsks]), one
 * line each, until each is unlocked or the next sync starts. */
@Composable
private fun LockedWalletsNotice() {
    if (LockedWalletAsks.walletIds.isEmpty()) return
    WalletSession.openGeneration // isOpen asks native: this read is what recomposes the notice when one opens
    LockedWalletAsks.stillLocked(WalletStore.wallets, WalletSession::isOpen).forEach { wallet ->
        HintCard(stringResource(R.string.shell_locked_not_sent, wallet.name), tone = NoticeTone.Warning)
    }
}

@Composable
private fun ShellTopBar(
    title: String,
    showStatus: Boolean,
    onOpenMenu: ((View) -> Unit)?,
    onBack: (() -> Unit)?,
    help: HelpTopic?,
    actions: (@Composable RowScope.() -> Unit)?,
) {
    Spacer(Modifier.height(Dimens.spaceL))
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) {
            val backLabel = stringResource(R.string.components_back)
            Icon(
                painter = painterResource(R.drawable.ic_angle_left),
                contentDescription = null,
                tint = AirNoxTheme.colors.textPrimary,
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable(role = Role.Button) { onBack() }
                    .minimumInteractiveComponentSize()
                    .semantics { contentDescription = backLabel },
            )
            Spacer(Modifier.width(Dimens.spaceXs))
        }
        // One line, cut with an ellipsis.
        Text(
            text = title,
            style = MaterialTheme.typography.headlineMedium,
            color = AirNoxTheme.colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (help != null) {
            Icon(
                painter = painterResource(R.drawable.ic_question_circle),
                contentDescription = null,
                tint = AirNoxTheme.colors.textSecondary,
                modifier = Modifier.helpControl(LocalView.current, help, stringResource(R.string.components_help)),
            )
        }
        if (actions != null) actions()
        if (onOpenMenu != null) {
            // The XML frame's own burger, so the focus can come back to it as a view when the drawer closes.
            AndroidView(
                factory = { context -> LayoutInflater.from(context).inflate(R.layout.part_top_bar_menu, null) },
                update = { burger -> burger.setOnClickListener(onOpenMenu) },
            )
        }
    }
    if (showStatus) {
        val statusRole = stringResource(R.string.shell_device_status)
        Row(Modifier.fillMaxWidth()) {
            Spacer(Modifier.weight(1f))
            Text(
                text = stringResource(rememberDeviceStatus().label),
                style = MaterialTheme.typography.labelSmall,
                color = AirNoxTheme.colors.textSecondary,
                modifier = Modifier.semantics { stateDescription = statusRole },
            )
        }
    }
    Spacer(Modifier.height(Dimens.spaceMl))
}

/** The three tabs, over a hairline. */
@Composable
internal fun ShellBottomBar(selected: WorkspaceTab?, onSelect: (WorkspaceTab) -> Unit) {
    Box(Modifier.fillMaxWidth().height(Dimens.dividerThickness).background(AirNoxTheme.colors.divider))
    NavigationBar(containerColor = AirNoxTheme.colors.surface) {
        WorkspaceTab.entries.forEach { tab ->
            NavigationBarItem(
                selected = tab == selected,
                onClick = { onSelect(tab) },
                icon = { Icon(painterResource(tab.icon), contentDescription = null) },
                label = {
                    val label = MaterialTheme.typography.labelSmall
                    Text(stringResource(tab.label), style = if (tab == selected) label.copy(fontWeight = FontWeight.Medium) else label)
                },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = AirNoxTheme.colors.accent,
                    selectedTextColor = AirNoxTheme.colors.accent,
                    unselectedIconColor = AirNoxTheme.colors.textTertiary,
                    unselectedTextColor = AirNoxTheme.colors.textTertiary,
                    indicatorColor = AirNoxTheme.colors.accent.copy(alpha = Alpha.washAccent),
                ),
            )
        }
    }
}
