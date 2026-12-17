package app.airnox.vault.ui.components

import android.view.View
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import app.airnox.vault.R
import app.airnox.vault.ui.theme.Dimens
import app.airnox.vault.ui.theme.AirNoxTheme

/** Shared screen frame: ONE header row — back, title, step chip, the [help] topic's control, actions — then the
 * scrollable body and an optional pinned footer. With [largeTitle] the row keeps back, the chip, help and the
 * actions, and the title opens the body under it, wrapped, never cut; a row that would hold nothing is left out. */
@Composable
fun ScreenScaffold(
    title: String,
    modifier: Modifier = Modifier,
    stepLabel: Pair<Int, Int>? = null,
    onBack: (() -> Unit)? = null,
    help: HelpTopic? = null,
    largeTitle: Boolean = false,
    actions: (@Composable RowScope.() -> Unit)? = null,
    footer: (@Composable ColumnScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(color = AirNoxTheme.colors.screen, modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = Dimens.screenPadding),
        ) {
            Spacer(Modifier.height(Dimens.spaceL))
            val rowHoldsSomething = !largeTitle || onBack != null || stepLabel != null || help != null || actions != null
            if (rowHoldsSomething) Row(verticalAlignment = Alignment.CenterVertically) {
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
                }
                if (largeTitle) {
                    Spacer(Modifier.weight(1f))
                } else {
                    if (onBack != null) Spacer(Modifier.width(Dimens.spaceXs))
                    // One line, cut with an ellipsis.
                    Text(
                        text = title,
                        style = MaterialTheme.typography.headlineMedium,
                        color = AirNoxTheme.colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
                if (stepLabel != null) StepChip(stepLabel.first, stepLabel.second)
                if (help != null) {
                    Icon(
                        painter = painterResource(R.drawable.ic_question_circle),
                        contentDescription = null,
                        tint = AirNoxTheme.colors.textSecondary,
                        modifier = Modifier.helpControl(LocalView.current, help, stringResource(R.string.components_help)),
                    )
                }
                if (actions != null) actions()
            }
            Spacer(Modifier.height(if (rowHoldsSomething) Dimens.spaceMl else Dimens.spaceXxxl))
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(Dimens.contentGap),
            ) {
                if (largeTitle) {
                    Text(text = title, style = MaterialTheme.typography.headlineMedium, color = AirNoxTheme.colors.textPrimary)
                }
                content()
            }
            if (footer != null) {
                Column(Modifier.fillMaxWidth().padding(top = Dimens.footerPaddingTop, bottom = Dimens.footerPaddingBottom)) {
                    footer()
                }
            }
        }
    }
}

/** The help control's touch, shape and spoken [label] on a title row ([ScreenScaffold], the workspace's bar): a
 * tap opens [topic] over [view]'s screen. */
internal fun Modifier.helpControl(view: View, topic: HelpTopic, label: String): Modifier = this
    .clip(CircleShape)
    .clickable(role = Role.Button) { HelpSheet.show(view, topic) }
    .minimumInteractiveComponentSize()
    .semantics { contentDescription = label }
