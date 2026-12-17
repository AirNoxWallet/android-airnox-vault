package app.airnox.vault.ui.theme

import androidx.appcompat.app.AppCompatDelegate
import org.junit.Assert.assertEquals
import org.junit.Test

/** The stored theme is read once per process and sets AppCompat's night mode; every change after it sets it again. */
class ThemeModeHolderTest {

    @Test
    fun eachModeHasItsNightMode() {
        assertEquals(AppCompatDelegate.MODE_NIGHT_NO, nightModeOf(ThemeMode.LIGHT))
        assertEquals(AppCompatDelegate.MODE_NIGHT_YES, nightModeOf(ThemeMode.DARK))
        assertEquals(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM, nightModeOf(ThemeMode.AUTO))
    }

    @Test
    fun theFirstLoadReadsAndAppliesAndLaterLoadsReadNothing() {
        val set = mutableListOf<Int>()
        val holder = ThemeModeHolder { set += it }
        assertEquals("AUTO until the store is read", ThemeMode.AUTO, holder.mode.value)
        var reads = 0
        holder.load { reads++; ThemeMode.DARK }
        assertEquals(ThemeMode.DARK, holder.mode.value)
        assertEquals(listOf(AppCompatDelegate.MODE_NIGHT_YES), set)
        holder.load { reads++; ThemeMode.LIGHT }
        assertEquals("a second activity reads nothing", 1, reads)
        assertEquals(ThemeMode.DARK, holder.mode.value)
        assertEquals(listOf(AppCompatDelegate.MODE_NIGHT_YES), set)
    }

    @Test
    fun aChangeIsInForceAndSetsItsNightMode() {
        val set = mutableListOf<Int>()
        val holder = ThemeModeHolder { set += it }
        holder.load { ThemeMode.AUTO }
        holder.apply(ThemeMode.LIGHT)
        assertEquals(ThemeMode.LIGHT, holder.mode.value)
        assertEquals(listOf(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM, AppCompatDelegate.MODE_NIGHT_NO), set)
    }
}
