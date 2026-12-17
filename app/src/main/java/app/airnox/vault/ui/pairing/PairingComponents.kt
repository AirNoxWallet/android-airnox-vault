package app.airnox.vault.ui.pairing

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.annotation.PluralsRes
import app.airnox.vault.R
import app.airnox.vault.ui.components.MonoText
import app.airnox.vault.ui.components.middleTruncate
import app.airnox.vault.ui.theme.Dimens
import app.airnox.vault.ui.theme.AirNoxTheme
import app.airnox.vault.ui.theme.figures
import app.airnox.vault.ui.theme.sasDigits
import androidx.compose.animation.core.animate
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import app.airnox.vault.ui.components.dropObscuredTouches

/** Pulsing "discoverable" mark for the BLE peripheral (device advertises, desktop connects). */
@Composable
fun RadarPulse(modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "radar") // not shown: a Compose animation label, read by tooling
    val ringScale by transition.animateFloat(
        initialValue = 0.5f,
        targetValue = 1.5f,
        animationSpec = infiniteRepeatable(animation = tween(1800), repeatMode = RepeatMode.Restart),
        label = "ringScale", // not shown: a Compose animation label, read by tooling
    )
    val ringAlpha by transition.animateFloat(
        initialValue = 0.45f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(animation = tween(1800), repeatMode = RepeatMode.Restart),
        label = "ringAlpha", // not shown: a Compose animation label, read by tooling
    )
    Box(modifier = modifier.size(Dimens.radarSize), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .size(Dimens.radarCore)
                .graphicsLayer {
                    scaleX = ringScale
                    scaleY = ringScale
                    alpha = ringAlpha
                }
                .clip(CircleShape)
                .background(AirNoxTheme.colors.accent),
        )
        // The pairing picture at the centre the pulse radiates from. Decorative: the screen's title and status
        // line say what is happening.
        Icon(
            painter = painterResource(R.drawable.ic_satellite),
            contentDescription = null,
            tint = AirNoxTheme.colors.accent,
        )
    }
}

/** The Short Authentication String, shown identically on both screens for the user to compare. */
@Composable
fun SasBlock(sas: String, modifier: Modifier = Modifier) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(Dimens.listGap)) {
            sas.forEach { ch ->
                val shape = RoundedCornerShape(Dimens.radiusInput)
                Box(
                    modifier = Modifier
                        .size(width = Dimens.sasCellWidth, height = Dimens.sasCellHeight)
                        .clip(shape)
                        .background(AirNoxTheme.colors.surfaceAlt)
                        .border(Dimens.borderHairline, AirNoxTheme.colors.border, shape),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = ch.toString(),
                        style = MaterialTheme.typography.sasDigits,
                        color = AirNoxTheme.colors.textPrimary,
                    )
                }
            }
        }
    }
}

/** One paired desktop; a tap opens it, or does what [onClickLabel] names to accessibility services, and [chevron]
 * says whether the row shows the "opens" glyph. The control only asks: the confirmation and the forget behind it
 * are the caller's. */
@Composable
fun PeerRow(
    peer: Peer,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onDelete: (() -> Unit)? = null,
    nowSeconds: Long? = null,
    onClickLabel: String? = null,
    chevron: Boolean = true,
) {
    val shape = RoundedCornerShape(Dimens.radiusCard)
    val reveal = with(LocalDensity.current) { Dimens.rowActionWidth.toPx() }
    // A drag's delta is physical; toward the end of the line is leftwards in a right-to-left locale.
    val towardEnd = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1f else -1f
    var shift by remember(peer.id) { mutableFloatStateOf(0f) }
    val scope = rememberCoroutineScope()
    val settle: suspend (Float) -> Unit = { to -> animate(shift, to) { value, _ -> shift = value } }
    val deleteLabel = stringResource(R.string.pairing_peer_delete)
    val swipe = if (onDelete == null) {
        Modifier
    } else {
        Modifier
            .draggable(
                orientation = Orientation.Horizontal,
                state = rememberDraggableState { delta -> shift = (shift + delta * towardEnd).coerceIn(0f, reveal) },
                onDragStopped = { settle(if (shift > reveal / 2) reveal else 0f) },
            )
            .semantics { customActions = listOf(CustomAccessibilityAction(deleteLabel) { onDelete(); true }) }
    }
    Box(modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
        if (onDelete != null && shift > 0f) {
            Box(
                Modifier
                    .align(Alignment.CenterStart)
                    .fillMaxHeight()
                    .width(Dimens.rowActionWidth)
                    .clip(shape)
                    .background(AirNoxTheme.colors.surfaceAlt)
                    .clickable {
                        scope.launch { settle(0f) }
                        onDelete()
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text(deleteLabel, style = MaterialTheme.typography.labelLarge, color = AirNoxTheme.colors.danger)
            }
        }
        val longUnseen = nowSeconds?.let { longUnseenCaption(peer.lastSeen, it) }
        PeerRowContent(peer, shape, swipe, shift, longUnseen, onDelete, onClickLabel, chevron) {
            if (shift > 0f) scope.launch { settle(0f) } else onClick()
        }
    }
}

@Composable
private fun PeerRowContent(
    peer: Peer,
    shape: Shape,
    swipe: Modifier,
    shift: Float,
    @PluralsRes longUnseen: Int?,
    onUnpair: (() -> Unit)?,
    onClickLabel: String?,
    chevron: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .offset { IntOffset(shift.roundToInt(), 0) }
            .fillMaxWidth()
            .clip(shape)
            .background(AirNoxTheme.colors.surface)
            .border(Dimens.borderHairline, AirNoxTheme.colors.border, shape)
            .then(swipe)
            .clickable(onClickLabel = onClickLabel) { onClick() }
            .padding(horizontal = Dimens.rowPaddingH, vertical = Dimens.spaceLg),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(peer.name, style = MaterialTheme.typography.titleMedium, color = AirNoxTheme.colors.textPrimary)
            MonoText(
                text = middleTruncate(peer.id, head = 8, tail = 8),
                color = AirNoxTheme.colors.textTertiary,
                style = MaterialTheme.typography.labelSmall,
            )
            // DEFAULT DENY is the state a fresh pairing leaves behind, so the list must be able to SAY
            // "no access" — rendering it as "0 wallet(s)" buries the one fact that decides whether this
            // desktop can ask for a signature.
            val access = if (peer.boundWallets.isEmpty()) {
                stringResource(R.string.pairing_no_wallet_access)
            } else {
                pluralStringResource(R.plurals.pairing_wallet_count, peer.boundWallets.size, peer.boundWallets.size)
            }
            Text(
                text = stringResource(
                    if (peer.proAllowed) R.string.pairing_peer_summary_pro else R.string.pairing_peer_summary,
                    stringResource(peer.transport.label),
                    access,
                ),
                style = MaterialTheme.typography.labelMedium,
                color = if (peer.boundWallets.isEmpty()) {
                    AirNoxTheme.colors.textTertiary
                } else {
                    AirNoxTheme.colors.textSecondary
                },
            )
            val lastSeen = lastSeenLabel(peer.lastSeen)
            Text(
                text = stringResource(lastSeen.text, lastSeen.formatted),
                style = MaterialTheme.typography.labelSmall,
                color = AirNoxTheme.colors.textTertiary,
            )
            if (longUnseen != null) {
                Text(
                    text = pluralStringResource(longUnseen, LONG_UNSEEN_DAYS, LONG_UNSEEN_DAYS),
                    style = MaterialTheme.typography.labelSmall,
                    color = AirNoxTheme.colors.warning,
                )
                // The swipe's own Unpair, in view: it only asks, as the swiped one does. Named for accessibility,
                // since several rows can carry one.
                if (onUnpair != null) {
                    val named = stringResource(R.string.pairing_peer_delete_named, peer.name.ifBlank { peer.id })
                    TextButton(onClick = onUnpair, modifier = Modifier.semantics { contentDescription = named }) {
                        Text(
                            stringResource(R.string.pairing_peer_delete),
                            style = MaterialTheme.typography.labelLarge,
                            color = AirNoxTheme.colors.danger,
                        )
                    }
                }
            }
        }
        if (chevron) {
            Text(
                stringResource(R.string.glyph_chevron_right),
                style = MaterialTheme.typography.titleLarge,
                color = AirNoxTheme.colors.textTertiary,
            )
        }
    }
}

@Composable
fun WalletAclRow(
    wallet: WalletSummary,
    checked: Boolean,
    onToggle: () -> Unit,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(Dimens.radiusCard)
    Row(
        modifier = modifier
            .dropObscuredTouches() // outside the row's click and its box, so neither sees a refused touch
            .fillMaxWidth()
            .clip(shape)
            .background(AirNoxTheme.colors.surface)
            .border(Dimens.borderHairline, AirNoxTheme.colors.border, shape)
            // The WHOLE row is the toggle, so `enabled` has to gate the row and not just the checkbox —
            // a disabled box beside a live row would still let a second tap race the write in flight.
            .clickable(enabled = enabled) { onToggle() }
            .padding(start = Dimens.rowPaddingH, end = Dimens.spaceS, top = Dimens.spaceM, bottom = Dimens.spaceM),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(wallet.name, style = MaterialTheme.typography.titleMedium, color = AirNoxTheme.colors.textPrimary)
            Text(wallet.seedModeLabel, style = MaterialTheme.typography.labelMedium, color = AirNoxTheme.colors.textSecondary)
        }
        Checkbox(checked = checked, onCheckedChange = { onToggle() }, enabled = enabled)
    }
}


@Composable
fun QrPlaceholder(modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(Dimens.radiusQrFrame)
    Box(
        modifier = modifier
            .size(Dimens.qrPlaceholder)
            .clip(shape)
            .background(AirNoxTheme.colors.surfaceAlt)
            .border(Dimens.borderHairline, AirNoxTheme.colors.border, shape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = stringResource(R.string.pairing_qr_placeholder),
            style = MaterialTheme.typography.headlineMedium.figures(),
            color = AirNoxTheme.colors.textTertiary,
        )
    }
}

// BodyText / HintCard moved to ui.components (Notices.kt) — shared across flows.
