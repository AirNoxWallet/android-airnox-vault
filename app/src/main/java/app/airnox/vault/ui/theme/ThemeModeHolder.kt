package app.airnox.vault.ui.theme

import androidx.appcompat.app.AppCompatDelegate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** AppCompat's night mode for [mode]: LIGHT and DARK force a half, AUTO follows the system. Pure. */
internal fun nightModeOf(mode: ThemeMode): Int = when (mode) {
    ThemeMode.LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
    ThemeMode.DARK -> AppCompatDelegate.MODE_NIGHT_YES
    ThemeMode.AUTO -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
}

/** The stored [ThemeMode] for the life of the process, and the night mode it sets. [load] reads it once, before
 * the first activity's resources are built; [apply] follows each change. Main thread only. */
internal class ThemeModeHolder(private val setNightMode: (Int) -> Unit) {
    private val current = MutableStateFlow(ThemeMode.AUTO)
    private var loaded = false

    /** The mode in force: AUTO until [load] has read the stored one. */
    val mode: StateFlow<ThemeMode> = current.asStateFlow()

    /** The first call reads the stored mode through [read] and applies it; later calls read nothing. */
    fun load(read: () -> ThemeMode) {
        if (loaded) return
        loaded = true
        apply(read())
    }

    /** [mode] becomes the one in force, and its night mode is set. */
    fun apply(mode: ThemeMode) {
        current.value = mode
        setNightMode(nightModeOf(mode))
    }

    companion object {
        /** The process's one holder, over AppCompat's default night mode. */
        val app: ThemeModeHolder by lazy { ThemeModeHolder(AppCompatDelegate::setDefaultNightMode) }
    }
}
