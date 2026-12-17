package app.airnox.vault.ui.theme

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/** The XML type scale's roles, read from the resources themselves: each text appearance's weight, its tracking,
 * and the optical size of the Inter face its family gives at that weight (headings light and
 * pulled together in the display cut, body and labels regular, emphasis medium, captions medium and tracked open). */
class TypeScaleRolesTest {

    private val root: File = repoRoot()
    private val styles: Map<String, Style> = readStyles()

    @Test
    fun eachRoleHasItsWeightTrackingAndOpticalSize() {
        ROLES.forEach { (name, role) ->
            val style = resolve(name)
            assertEquals("$name: weight", role.weight, style.getValue("android:textFontWeight").toInt())
            assertEquals("$name: tracking", role.tracking, float(style.getValue("android:letterSpacing")), 1e-6f)
            val face = faceOf(name, style)
            assertEquals("$name: optical size of its face", role.opticalSize, face.getValue("opsz"), 0f)
        }
    }

    @Test
    fun everyWeightAnAppearanceAsksForIsAFaceOfItsFamily() {
        styles.keys.filter { it.startsWith("TextAppearance.AirNox") }.forEach { name ->
            val style = resolve(name)
            assertEquals("$name: both family attributes name one family", style["fontFamily"], style["android:fontFamily"])
            if (style["android:textFontWeight"] != null) faceOf(name, style)
        }
    }

    @Test
    fun theWidgetStylesPickTheirRole() {
        mapOf(
            "Widget.AirNox.Button" to "TextAppearance.AirNox.Button",
            "Widget.AirNox.Button.LowEmphasis" to "TextAppearance.AirNox.Button.Quiet",
            "Widget.AirNox.Button.LowEmphasis.Danger" to "TextAppearance.AirNox.Button",
            "Widget.AirNox.Button.Dialog" to "TextAppearance.AirNox.Button",
            "Widget.AirNox.Button.Dialog.Secondary" to "TextAppearance.AirNox.Button.Quiet",
            "Widget.AirNox.SelectableChip" to "TextAppearance.AirNox.Label.Strong",
            "Widget.AirNox.TextView.Caption" to "TextAppearance.AirNox.Micro.Strong",
            "Widget.AirNox.TintBadge" to "TextAppearance.AirNox.Micro.Tag",
        ).forEach { (widget, appearance) ->
            assertEquals("$widget's text appearance", "@style/$appearance", resolve(widget)["android:textAppearance"])
        }
        val bar = resolve("Widget.AirNox.BottomNavigation")
        assertEquals("the current tab's label", "@style/TextAppearance.AirNox.Micro.Selected", bar["itemTextAppearanceActive"])
        assertEquals("the other tabs' labels", "@style/TextAppearance.AirNox.Micro", bar["itemTextAppearanceInactive"])
        assertEquals("the current tab's label is not bolded over its role", "false", bar["itemTextAppearanceActiveBoldEnabled"])
        mapOf(
            "view_network_badge" to "the network badge's ticker" to "TextAppearance.AirNox.Micro.Figures.Strong",
            "item_sas_cell" to "a SAS character" to "TextAppearance.AirNox.H2.Figures",
        ).forEach { (layout, appearance) ->
            assertEquals(layout.second, listOf("@style/$appearance"), appearancesIn(layout.first))
        }
        assertEquals(
            "a verified address's network header",
            "@style/TextAppearance.AirNox.Title",
            elementsOf("part_address_header").single { it.getAttribute("android:id") == "@+id/network" }
                .getAttribute("android:textAppearance"),
        )
    }

    private fun elementsOf(layout: String): List<Element> =
        parse("app/src/main/res/layout/$layout.xml").let { root ->
            listOf(root) + root.getElementsByTagName("*").let { nodes -> (0 until nodes.length).map { nodes.item(it) as Element } }
        }

    private fun appearancesIn(layout: String): List<String> =
        elementsOf(layout).map { it.getAttribute("android:textAppearance") }.filter { it.isNotEmpty() }

    // ── resources ──────────────────────────────────────────────────────────────────────────────────

    /** [parent] is the attribute as written (empty: none), null when the style has no parent attribute. */
    private class Style(val parent: String?, val items: Map<String, String>)

    /** [name]'s items with every ancestor's under them: an explicit parent, else the name up to its last dot. */
    private fun resolve(name: String): Map<String, String> {
        val style = styles[name] ?: error("no style $name")
        val parent = style.parent ?: name.substringBeforeLast('.', "")
        val inherited = if (parent in styles) resolve(parent) else emptyMap()
        return inherited + style.items
    }

    /** The face [style]'s family declares at its weight, as its variation axes; fails if the family has none. */
    private fun faceOf(name: String, style: Map<String, String>): Map<String, Float> {
        val family = style.getValue("android:fontFamily").removePrefix("@font/")
        val weight = style.getValue("android:textFontWeight").toInt()
        val fonts = parse("app/src/main/res/font/$family.xml").getElementsByTagName("font")
        val faces = (0 until fonts.length).map { fonts.item(it) as Element }
        val face = faces.filter { it.getAttribute("android:fontWeight").toInt() == weight }
        assertEquals("$name: the family $family has one face at weight $weight", 1, face.size)
        val axes = face.single().getAttribute("android:fontVariationSettings").split(',').associate { setting ->
            val (axis, value) = setting.trim().split(Regex("\\s+"))
            axis.trim('\'') to value.toFloat()
        }
        assertEquals("$name: the $family face at $weight is Inter's own instance at $weight", weight.toFloat(), axes["wght"])
        assertTrue("$name: the $family face at $weight names its optical size", "opsz" in axes)
        return axes
    }

    private fun float(value: String): Float {
        if (!value.startsWith("@dimen/")) return value.toFloat()
        val name = value.removePrefix("@dimen/")
        val items = parse("app/src/main/res/values/dimens.xml").getElementsByTagName("item")
        val found = (0 until items.length).map { items.item(it) as Element }.filter { it.getAttribute("name") == name }
        assertEquals("one float dimen $name", 1, found.size)
        return found.single().textContent.trim().toFloat()
    }

    private fun readStyles(): Map<String, Style> =
        listOf("app/src/main/res/values/type.xml", "app/src/main/res/values/styles.xml").flatMap { path ->
            val nodes = parse(path).getElementsByTagName("style")
            (0 until nodes.length).map { nodes.item(it) as Element }.map { node ->
                val items = node.getElementsByTagName("item")
                node.getAttribute("name") to Style(
                    parent = if (node.hasAttribute("parent")) node.getAttribute("parent") else null,
                    items = (0 until items.length).map { items.item(it) as Element }
                        .associate { it.getAttribute("name") to it.textContent.trim() },
                )
            }
        }.toMap()

    private fun parse(path: String): Element {
        val file = File(root, path)
        assertTrue("no $path", file.isFile)
        return DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).documentElement
    }

    private fun repoRoot(): File {
        // Unit tests run with the module directory as the working directory; walk up for any runner that does not.
        var dir: File? = File(".").absoluteFile
        while (dir != null) {
            if (File(dir, "app/src/main/res").isDirectory) return dir
            dir = dir.parentFile
        }
        error("no repository root found from ${File(".").absolutePath}")
    }

    private data class Role(val weight: Int, val tracking: Float, val opticalSize: Float)

    private companion object {
        // Inter's text cut; a heading is set in the cut of its own size, as a browser's automatic optical sizing does.
        const val TEXT = 14f

        val ROLES: List<Pair<String, Role>> = listOf(
            "TextAppearance.AirNox.H1" to Role(300, -0.02f, 24f),
            "TextAppearance.AirNox.H1.Figures" to Role(300, -0.02f, 24f),
            "TextAppearance.AirNox.H2" to Role(300, -0.015f, 20f),
            "TextAppearance.AirNox.H2.Figures" to Role(500, -0.015f, 20f),
            "TextAppearance.AirNox.Title" to Role(400, -0.01f, 18f),
            "TextAppearance.AirNox.TitleS" to Role(400, 0f, TEXT),
            "TextAppearance.AirNox.TitleS.Strong" to Role(500, 0f, TEXT),
            "TextAppearance.AirNox.Body" to Role(400, 0f, TEXT),
            "TextAppearance.AirNox.Body.Figures" to Role(400, 0f, TEXT),
            "TextAppearance.AirNox.BodyS" to Role(400, 0f, TEXT),
            "TextAppearance.AirNox.BodyS.Figures" to Role(400, 0f, TEXT),
            "TextAppearance.AirNox.Button" to Role(500, 0f, TEXT),
            "TextAppearance.AirNox.Button.Figures" to Role(500, 0f, TEXT),
            "TextAppearance.AirNox.Button.Quiet" to Role(400, 0f, TEXT),
            "TextAppearance.AirNox.Label" to Role(400, 0f, TEXT),
            "TextAppearance.AirNox.Label.Strong" to Role(500, 0f, TEXT),
            "TextAppearance.AirNox.Micro" to Role(400, 0f, TEXT),
            "TextAppearance.AirNox.Micro.Selected" to Role(500, 0f, TEXT),
            "TextAppearance.AirNox.Micro.Strong" to Role(500, 0.09f, TEXT),
            "TextAppearance.AirNox.Micro.Tag" to Role(500, 0.02f, TEXT),
            "TextAppearance.AirNox.Micro.Figures" to Role(400, 0f, TEXT),
            "TextAppearance.AirNox.Micro.Figures.Strong" to Role(500, 0f, TEXT),
        )
    }
}
