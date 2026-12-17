package app.airnox.vault.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import app.airnox.vault.ui.components.findActivity

/** User-selectable theme preference. AUTO follows the Android system setting. */
enum class ThemeMode {
    LIGHT,
    DARK,
    AUTO,
}

/** The Material 3 [ColorScheme] as a projection of [AirNoxColors], not a second reader of the same resources,
 * which would drift. Pure, so the caller can [remember] it. */
private fun materialSchemeOf(colors: AirNoxColors): ColorScheme = with(colors) {
    // The Material baseline for the half, with our roles over the slots the app's components touch. The slots left
    // alone are the ones no screen reads (secondary/tertiary containers, inverse, scrim).
    val baseline = if (isDark) darkColorScheme() else lightColorScheme()
    baseline.copy(
        primary = accent,
        onPrimary = onAccent,
        background = screen,
        onBackground = textPrimary,
        surface = surface,
        onSurface = textPrimary,
        surfaceVariant = surfaceAlt,
        onSurfaceVariant = textSecondary,
        outline = border,
        outlineVariant = divider,
        error = danger,
        onError = onAccent,
    )
}

/** Entry point for reading the brand colour roles from anywhere in the tree. */
object AirNoxTheme {
    val colors: AirNoxColors
        @Composable
        @ReadOnlyComposable
        get() = LocalAirNoxColors.current
}

@Composable
fun AirNoxVaultTheme(
    themeMode: ThemeMode = ThemeMode.AUTO,
    content: @Composable () -> Unit,
) {
    val dark = when (themeMode) {
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
        ThemeMode.AUTO -> isSystemInDarkTheme()
    }
    val extended = if (dark) darkAirNoxColors() else lightAirNoxColors()
    // AirNoxColors is a data class, so this re-runs only when a resource actually resolved differently.
    val scheme = remember(extended) { materialSchemeOf(extended) }

    // Keep the system-bar icons legible against the RESOLVED theme (not the system uiMode), so a
    // persisted override opposite to the system never leaves low-contrast status/navigation icons.
    val view = LocalView.current
    if (!view.isInEditMode) {
        val window = view.context.findActivity()?.window
        if (window != null) {
            SideEffect {
                val controller = WindowCompat.getInsetsController(window, view)
                controller.isAppearanceLightStatusBars = !dark
                controller.isAppearanceLightNavigationBars = !dark
            }
        }
    }

    CompositionLocalProvider(LocalAirNoxColors provides extended) {
        MaterialTheme(
            colorScheme = scheme,
            typography = airnoxTypography(),
            shapes = airnoxShapes(),
            content = content,
        )
    }
}
