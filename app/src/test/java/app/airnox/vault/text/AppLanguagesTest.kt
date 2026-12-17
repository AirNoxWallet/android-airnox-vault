package app.airnox.vault.text

import app.airnox.vault.R
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/** The language list ([AppLanguages]) derived from what a build carries: the configs a build writes are planted as
 * tag lists (the source language alone, a debug build's drafts with the pseudolocales, a release's promoted ones),
 * and each language is named in itself by an untranslated string, or by the platform for a tag those do not name. */
class AppLanguagesTest {

    private val names: Map<Int, String> = R.string::class.java.fields.associate { it.getInt(null) to it.name }

    @Test
    fun `the source language alone is the one choice`() {
        assertEquals(listOf("en-US"), AppLanguages.choices(listOf("en-US")))
    }

    @Test
    fun `a debug build's drafts are choices and its pseudolocales are not`() {
        // What the build writes for a debug variant with a draft in src/debug and a promoted language in src/main.
        val debug = listOf("en-US", "ru", "uk", "en-XA", "ar-XB")
        assertEquals(listOf("en-US", "ru", "uk"), AppLanguages.choices(debug))
        assertEquals(listOf("en-US", "uk"), AppLanguages.choices(listOf("en-US", "uk")))
    }

    @Test
    fun `a new language directory is a new choice with no change here`() {
        val before = AppLanguages.choices(listOf("en-US", "ru"))
        val after = AppLanguages.choices(listOf("en-US", "ru", "zh-CN", "pt-PT", "pt"))
        assertEquals(listOf("en-US", "pt", "pt-PT", "ru", "zh-CN"), after)
        assertTrue(after.containsAll(before))
    }

    @Test
    fun `each tag is one choice in its canonical form, and an empty or undetermined one is none`() {
        val carried = listOf("zh-cn", "en-US", " en-us ", "zh-CN", "", "und")
        assertEquals(listOf("en-US", "zh-CN"), AppLanguages.choices(carried))
    }

    @Test
    fun `the pseudolocales are the fake regions only`() {
        assertTrue(AppLanguages.isPseudo("en-XA"))
        assertTrue(AppLanguages.isPseudo("ar-XB"))
        assertFalse(AppLanguages.isPseudo("en-US"))
        assertFalse(AppLanguages.isPseudo("ar"))
        assertFalse(AppLanguages.isPseudo("zh-CN"))
    }

    @Test
    fun `every language the app may carry has its own name`() {
        val tags = listOf("en", "ru", "uk", "es", "pt", "pt-PT", "fr", "tr", "ar", "hi", "vi", "ko", "zh-CN")
        val named = tags.associateWith { AppLanguages.nameOf(it)?.let(names::get) }
        assertEquals(tags.associateWith { "language_name_" + it.lowercase().replace('-', '_') }, named)
    }

    @Test
    fun `a regional tag takes its language's name only where that name has no region`() {
        assertEquals(R.string.language_name_en, AppLanguages.nameOf("en-US"))
        assertEquals(R.string.language_name_pt, AppLanguages.nameOf("pt-BR"))
        assertEquals(R.string.language_name_pt_pt, AppLanguages.nameOf("pt-pt"))
        assertNull("Simplified only", AppLanguages.nameOf("zh-TW"))
        assertNull(AppLanguages.nameOf("de"))
    }

    @Test
    fun `a tag no string names is named by the platform in itself`() {
        assertEquals("Deutsch", AppLanguages.platformName("de"))
        assertEquals("Français (Canada)", AppLanguages.platformName("fr-CA"))
    }

    @Test
    fun `the names are not translated`() {
        val source = listOf(File("src"), File("app/src")).map { File(it, "main/res/values/strings.xml") }
            .first { it.isFile }
        val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(source)
            .documentElement.getElementsByTagName("string")
        val strings = (0 until nodes.length).map { nodes.item(it) as Element }
            .filter { it.getAttribute("name").startsWith("language_name_") }
        assertEquals(13, strings.size)
        val translated = strings.filter { it.getAttribute("translatable") != "false" }.map { it.getAttribute("name") }
        assertEquals(emptyList<String>(), translated)
    }
}
