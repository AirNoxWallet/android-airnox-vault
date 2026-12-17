package app.airnox.vault.ui.components

import app.airnox.vault.R
import app.airnox.vault.text.ShownText
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import org.w3c.dom.Node

/** The help registry ([HelpTopic]) and its strings: each topic's two ids are the resources named after it, every
 * `help_*` string is a topic's, and a body is plain paragraphs separated by one blank line. */
class HelpTopicTest {

    private val names: Map<Int, String> = R.string::class.java.fields.associate { it.getInt(null) to it.name }

    private fun source(): Map<String, Element> =
        strings(listOf(File("src"), File("app/src")).map { File(it, "main/res/values/strings.xml") }.first { it.isFile })

    private fun strings(file: File): Map<String, Element> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = doc.documentElement.getElementsByTagName("string")
        return (0 until nodes.length).map { nodes.item(it) as Element }.associateBy { it.getAttribute("name") }
    }

    /** Whether [string] holds anything but text: an element (`<b>`, `<a>`), a comment, or a tag escaped as text. */
    private fun carriesMarkup(string: Element): Boolean {
        val children = string.childNodes
        val plain = (0 until children.length).all { children.item(it).nodeType in TEXT_NODES }
        val shown = ShownText.of(string.textContent)
        return !plain || '<' in shown || '>' in shown
    }

    @Test
    fun `every topic's strings are named after it`() {
        assertTrue(HelpTopic.entries.isNotEmpty())
        for (topic in HelpTopic.entries) {
            val stem = "help_${topic.name.lowercase()}"
            assertEquals(topic.name, "${stem}_title", names[topic.title])
            assertEquals(topic.name, "${stem}_body", names[topic.body])
        }
    }

    @Test
    fun `every help string is a topic's`() {
        val topics = HelpTopic.entries.flatMap { listOf(names[it.title], names[it.body]) }.toSet()
        val help = source().keys.filter { it.startsWith("help_") }
        assertTrue("the scan sees no help string", help.isNotEmpty())
        assertEquals(emptyList<String>(), help.filter { it !in topics })
    }

    @Test
    fun `a body is plain paragraphs separated by one blank line`() {
        val strings = source()
        for (topic in HelpTopic.entries) {
            val key = names.getValue(topic.body)
            val string = strings.getValue(key)
            assertTrue("$key carries markup", !carriesMarkup(string))
            val shown = ShownText.of(string.textContent)
            val paragraphs = shown.split("\n\n")
            assertTrue("$key has an empty paragraph", paragraphs.none { it.isBlank() })
            assertTrue("$key breaks a paragraph", paragraphs.none { '\n' in it || it != it.trim() })
        }
    }

    @Test
    fun `an element, a comment or an escaped tag in a body is markup`() {
        val file = File.createTempFile("strings", ".xml").apply { deleteOnExit() }
        file.writeText(
            "<resources>" +
                "<string name=\"bold\">Dim <b>first</b></string>" +
                "<string name=\"link\"><a href=\"https://airnox.app\">airnox.app</a></string>" +
                "<string name=\"note\">Dim<!-- a note --> first</string>" +
                "<string name=\"escaped\">Dim &lt;i&gt;first</string>" +
                "<string name=\"plain\">Dim first.\\n\\nThen soft.</string>" +
                "</resources>",
        )
        val found = strings(file).filterValues(::carriesMarkup).keys
        assertEquals(setOf("bold", "link", "note", "escaped"), found)
    }

    private companion object {
        val TEXT_NODES = setOf(Node.TEXT_NODE, Node.CDATA_SECTION_NODE)
    }
}
