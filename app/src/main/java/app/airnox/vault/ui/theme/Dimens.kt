package app.airnox.vault.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.unit.Dp
import app.airnox.vault.R

/** The spacing, radius and size scale, read from `res/values/dimens.xml`. */
object Dimens {
    // ── Spacing ladder ─────────────────────────────────────────────────────────────────────────
    val spaceXxs: Dp @Composable @ReadOnlyComposable get() = dimensionResource(R.dimen.space_xxs)
    val spaceXs: Dp @Composable @ReadOnlyComposable get() = dimensionResource(R.dimen.space_xs)
    val spaceS: Dp @Composable @ReadOnlyComposable get() = dimensionResource(R.dimen.space_s)
    val spaceM: Dp @Composable @ReadOnlyComposable get() = dimensionResource(R.dimen.space_m)
    val spaceMl: Dp @Composable @ReadOnlyComposable get() = dimensionResource(R.dimen.space_ml)
    val spaceL: Dp @Composable @ReadOnlyComposable get() = dimensionResource(R.dimen.space_l)
    val spaceLg: Dp @Composable @ReadOnlyComposable get() = dimensionResource(R.dimen.space_lg)
    val spaceXl: Dp @Composable @ReadOnlyComposable get() = dimensionResource(R.dimen.space_xl)
    val spaceXxl: Dp @Composable @ReadOnlyComposable get() = dimensionResource(R.dimen.space_xxl)
    val spaceXxxl: Dp @Composable @ReadOnlyComposable get() = dimensionResource(R.dimen.space_xxxl)

    // ── Semantic spacing ──────────────────────────────────────────────────────────────────────
    val screenPadding: Dp @Composable @ReadOnlyComposable get() = dimensionResource(R.dimen.screen_padding)
    val listGap: Dp @Composable @ReadOnlyComposable get() = dimensionResource(R.dimen.list_gap)
    val contentGap: Dp @Composable @ReadOnlyComposable get() = dimensionResource(R.dimen.content_gap)
    val rowPaddingV: Dp @Composable @ReadOnlyComposable get() = dimensionResource(R.dimen.row_padding_v)
    val rowPaddingH: Dp @Composable @ReadOnlyComposable get() = dimensionResource(R.dimen.row_padding_h)
    val footerPaddingTop: Dp
        @Composable @ReadOnlyComposable get() = dimensionResource(R.dimen.footer_padding_top)
    val footerPaddingBottom: Dp
        @Composable @ReadOnlyComposable get() = dimensionResource(R.dimen.footer_padding_bottom)

    // ── Radii ─────────────────────────────────────────────────────────────────────────────────
    val radiusCard: Dp @Composable @ReadOnlyComposable get() = dimensionResource(R.dimen.radius_card)
    val radiusButton: Dp @Composable @ReadOnlyComposable get() = dimensionResource(R.dimen.radius_button)
    val badgeRadius: Dp @Composable @ReadOnlyComposable get() = dimensionResource(R.dimen.badge_radius)
    val radiusInput: Dp @Composable @ReadOnlyComposable get() = dimensionResource(R.dimen.radius_input)
    val radiusQrFrame: Dp @Composable @ReadOnlyComposable get() = dimensionResource(R.dimen.radius_qr_frame)
    val radiusRail: Dp @Composable @ReadOnlyComposable get() = dimensionResource(R.dimen.radius_rail)
    val pill: Dp @Composable @ReadOnlyComposable get() = dimensionResource(R.dimen.pill)

    // ── Strokes and lines ─────────────────────────────────────────────────────────────────────
    val borderHairline: Dp
        @Composable @ReadOnlyComposable get() = dimensionResource(R.dimen.border_hairline)
    val dividerThickness: Dp
        @Composable @ReadOnlyComposable get() = dimensionResource(R.dimen.divider_thickness)
    val fieldRailWidth: Dp
        @Composable @ReadOnlyComposable get() = dimensionResource(R.dimen.field_rail_width)

    // ── Controls ──────────────────────────────────────────────────────────────────────────────
    val buttonHeight: Dp @Composable @ReadOnlyComposable get() = dimensionResource(R.dimen.button_height)
    val emptyStateIcon: Dp
        @Composable @ReadOnlyComposable get() = dimensionResource(R.dimen.empty_state_icon)
    val rowActionWidth: Dp
        @Composable @ReadOnlyComposable get() = dimensionResource(R.dimen.row_action_width)
    val stepChipPaddingH: Dp
        @Composable @ReadOnlyComposable get() = dimensionResource(R.dimen.step_chip_padding_h)
    val stepChipPaddingV: Dp
        @Composable @ReadOnlyComposable get() = dimensionResource(R.dimen.step_chip_padding_v)
    val selectableChipPaddingH: Dp
        @Composable @ReadOnlyComposable get() = dimensionResource(R.dimen.selectable_chip_padding_h)
    val selectableChipPaddingV: Dp
        @Composable @ReadOnlyComposable get() = dimensionResource(R.dimen.selectable_chip_padding_v)

    // ── Named element sizes ───────────────────────────────────────────────────────────────────
    val fabInset: Dp @Composable @ReadOnlyComposable get() = dimensionResource(R.dimen.fab_inset)
    val networkBadge: Dp @Composable @ReadOnlyComposable get() = dimensionResource(R.dimen.network_badge)
    val radarSize: Dp @Composable @ReadOnlyComposable get() = dimensionResource(R.dimen.radar_size)
    val radarCore: Dp @Composable @ReadOnlyComposable get() = dimensionResource(R.dimen.radar_core)
    val sasCellWidth: Dp @Composable @ReadOnlyComposable get() = dimensionResource(R.dimen.sas_cell_width)
    val sasCellHeight: Dp
        @Composable @ReadOnlyComposable get() = dimensionResource(R.dimen.sas_cell_height)
    val qrPlaceholder: Dp
        @Composable @ReadOnlyComposable get() = dimensionResource(R.dimen.qr_placeholder)
    val hashSide: Dp @Composable @ReadOnlyComposable get() = dimensionResource(R.dimen.hash_side)

    // ── Icons ─────────────────────────────────────────────────────────────────────────────────
    /** A line icon at text size: for a HERO drawable drawn small. A standard drawable needs no size of its own. */
    val iconSize: Dp @Composable @ReadOnlyComposable get() = dimensionResource(R.dimen.icon_size)
}
