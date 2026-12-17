package app.airnox.vault.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.colorResource
import app.airnox.vault.R

/** Brand color roles that do not map cleanly onto the Material 3 [androidx.compose.material3.ColorScheme] slots
 * (secondary/tertiary text, success, alternate surface, borders/dividers). */
@Immutable
data class AirNoxColors(
    val screen: Color,
    val surface: Color,
    val surfaceAlt: Color,
    val border: Color,
    val divider: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textTertiary: Color,
    val accent: Color,
    val accentSelected: Color,
    /** Label color over an [accentSelected] (or [accent]) fill. */
    val onAccent: Color,
    val success: Color,
    val warning: Color,
    val danger: Color,
    val isDark: Boolean,
)

@Composable
@ReadOnlyComposable
fun darkAirNoxColors(): AirNoxColors = AirNoxColors(
    screen = colorResource(R.color.dark_bg_screen),
    surface = colorResource(R.color.dark_surface),
    surfaceAlt = colorResource(R.color.dark_surface_2),
    border = colorResource(R.color.dark_border_card),
    divider = colorResource(R.color.dark_divider),
    textPrimary = colorResource(R.color.dark_text_primary),
    textSecondary = colorResource(R.color.dark_text_secondary),
    textTertiary = colorResource(R.color.dark_text_tertiary),
    accent = colorResource(R.color.accent),
    accentSelected = colorResource(R.color.accent_selected),
    onAccent = colorResource(R.color.white),
    success = colorResource(R.color.dark_success),
    warning = colorResource(R.color.dark_warning),
    danger = colorResource(R.color.dark_danger),
    isDark = true,
)

@Composable
@ReadOnlyComposable
fun lightAirNoxColors(): AirNoxColors = AirNoxColors(
    screen = colorResource(R.color.light_bg_screen),
    surface = colorResource(R.color.light_surface),
    // The light half has no second surface tone: a card and the tint behind a chip are the same white.
    surfaceAlt = colorResource(R.color.light_surface),
    border = colorResource(R.color.light_border),
    divider = colorResource(R.color.light_divider),
    textPrimary = colorResource(R.color.light_text_primary),
    textSecondary = colorResource(R.color.light_text_secondary),
    textTertiary = colorResource(R.color.light_text_tertiary),
    accent = colorResource(R.color.accent),
    accentSelected = colorResource(R.color.accent_selected),
    onAccent = colorResource(R.color.white),
    success = colorResource(R.color.light_success),
    warning = colorResource(R.color.light_warning),
    danger = colorResource(R.color.light_danger),
    isDark = false,
)

/** No default palette: which half is in force is a runtime decision (the user's [ThemeMode]), and a default would
 * hand a screen composed outside [AirNoxVaultTheme] a plausible-looking light palette instead of saying the theme
 * is missing. */
val LocalAirNoxColors = staticCompositionLocalOf<AirNoxColors> {
    error("AirNoxTheme.colors was read outside AirNoxVaultTheme — wrap the content in the theme")
}
