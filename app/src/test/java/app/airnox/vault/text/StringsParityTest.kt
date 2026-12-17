package app.airnox.vault.text

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Every translation carries the source's keys, the same placeholders, and every plural category of its language.
 * The first case scans the real tree; the rest plant each kind of drift in a scratch one. */
class StringsParityTest {

    @get:Rule val tmp = TemporaryFolder()

    private fun appSrc(): File =
        listOf(File("src"), File("app/src")).firstOrNull { File(it, "main/res/values/strings.xml").isFile }
            ?: error("app/src not found from ${File(".").absolutePath}")

    @Test
    fun `the shipped tree and its drafts match the English source`() {
        val roots = appSrc().listFiles { f -> File(f, "res").isDirectory }.orEmpty().map { File(it, "res") }
        val source = StringsParity.parse(File(appSrc(), "main/res/values/strings.xml"))
        // Not vacuous: the scan sees the real source.
        assertTrue("${source.strings.size} strings", source.strings.size > 500)
        assertTrue("${source.plurals.size} plurals", source.plurals.size >= 10)
        assertTrue("main/res is not among $roots", roots.any { it.parentFile.name == "main" })
        assertEquals(emptyList<String>(), StringsParity.scan(roots))
    }

    private val sourceXml = """
        <string name="plain">Wallets</string>
        <string name="sent">Sent <xliff:g id="amount" example="1.5">%1${'$'}s</xliff:g> in <xliff:g id="n" example="2">%2${'$'}d</xliff:g> steps (50%%)</string>
        <string name="glyph" translatable="false">›</string>
        <string name="literal" formatted="false">100% sure</string>
        <plurals name="wallets">
            <item quantity="one"><xliff:g id="count" example="1">%1${'$'}d</xliff:g> wallet</item>
            <item quantity="other"><xliff:g id="count" example="2">%1${'$'}d</xliff:g> wallets</item>
        </plurals>
        <string-array name="steps"><item>First %1${'$'}s</item><item>Second</item></string-array>
    """

    private val ruXml = """
        <string name="plain">Кошельки</string>
        <string name="sent">Отправлено <xliff:g id="amount" example="1.5">%1${'$'}s</xliff:g> за %2${'$'}d шага (50%%)</string>
        <string name="literal" formatted="false">100% точно</string>
        <plurals name="wallets">
            <item quantity="one">%1${'$'}d кошелёк</item>
            <item quantity="few">%1${'$'}d кошелька</item>
            <item quantity="many">%1${'$'}d кошельков</item>
            <item quantity="other">%1${'$'}d кошелька</item>
        </plurals>
        <string-array name="steps"><item>Первый %1${'$'}s</item><item>Второй</item></string-array>
    """

    private fun write(dir: File, body: String) {
        dir.mkdirs()
        File(dir, "strings.xml").writeText(
            "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n" +
                "<resources xmlns:xliff=\"urn:oasis:names:tc:xliff:document:1.2\">$body</resources>\n",
        )
    }

    /** A scratch app/src with [main] locales under main/res and [debug] locales under debug/res. */
    private fun scan(main: Map<String, String> = emptyMap(), debug: Map<String, String> = emptyMap(), source: String = sourceXml): List<String> {
        val src = tmp.newFolder()
        write(File(src, "main/res/values"), source)
        for ((dir, body) in main) write(File(src, "main/res/$dir"), body)
        for ((dir, body) in debug) write(File(src, "debug/res/$dir"), body)
        return StringsParity.scan(listOf(File(src, "main/res"), File(src, "debug/res")))
    }

    private fun assertOnly(findings: List<String>, vararg expected: String) {
        assertEquals("findings: $findings", expected.size, findings.size)
        expected.forEachIndexed { i, e -> assertTrue("finding ${i + 1} '${findings[i]}' does not say '$e'", findings[i].contains(e)) }
    }

    @Test
    fun `a complete translation, shipped or a draft, has no findings`() {
        assertOnly(scan(main = mapOf("values-ru" to ruXml)))
        assertOnly(scan(debug = mapOf("values-ru" to ruXml)))
    }

    @Test
    fun `a missing key fails`() {
        assertOnly(scan(debug = mapOf("values-ru" to ruXml.replace("<string name=\"plain\">Кошельки</string>", ""))), "plain: missing")
    }

    @Test
    fun `a key the source does not have, or does not translate, fails`() {
        assertOnly(scan(main = mapOf("values-ru" to ruXml + "<string name=\"gone\">Нет</string>")), "gone: not in the source")
        assertOnly(scan(main = mapOf("values-ru" to ruXml + "<string name=\"glyph\">›</string>")), "glyph: translates an untranslatable string")
        assertOnly(
            scan(main = mapOf("values-ru" to ruXml + "<string name=\"glyph\" translatable=\"false\">›</string>")),
            "glyph: an untranslatable string in a locale",
        )
    }

    @Test
    fun `a placeholder that moved, changed its conversion or went missing fails`() {
        val swapped = ruXml.replace("за %2\$d шага", "за %2\$s шага")
        assertOnly(scan(main = mapOf("values-ru" to swapped)), "sent: placeholders")
        val dropped = ruXml.replace("за %2\$d шага", "за несколько шагов")
        assertOnly(scan(main = mapOf("values-ru" to dropped)), "sent: placeholders")
        val renumbered = ruXml.replace(">%1\$s</xliff:g> за %2\$d", ">%2\$s</xliff:g> за %1\$d")
        assertOnly(scan(main = mapOf("values-ru" to renumbered)), "sent: placeholders")
        val oneWithoutCount = ruXml.replace("%1\$d кошелёк", "Один кошелёк")
        assertOnly(scan(main = mapOf("values-ru" to oneWithoutCount)), "wallets[one]: placeholders")
        val arrayItem = ruXml.replace("Первый %1\$s", "Первый")
        assertOnly(scan(main = mapOf("values-ru" to arrayItem)), "steps: items")
    }

    @Test
    fun `a literal percent and a formatted-false string carry no placeholders`() {
        assertEquals(emptySet<StringsParity.Slot>(), StringsParity.slots("50%% done"))
        assertEquals(setOf(StringsParity.Slot(1, "s"), StringsParity.Slot(2, "d")), StringsParity.slots("%s of %d%n"))
        assertEquals(setOf(StringsParity.Slot(2, "tY")), StringsParity.slots("%2\$tY"))
        assertOnly(scan(main = mapOf("values-ru" to ruXml.replace("100% точно", "100% точно %1\$s"))))
    }

    @Test
    fun `a missing plural category fails, and so does one the language does not have`() {
        val noFew = ruXml.replace("<item quantity=\"few\">%1\$d кошелька</item>", "")
        assertOnly(scan(main = mapOf("values-ru" to noFew)), "wallets: categories [many, one, other], ru needs [few, many, one, other]")
        val withZero = ruXml.replace("<plurals name=\"wallets\">", "<plurals name=\"wallets\"><item quantity=\"zero\">%1\$d</item>")
        assertOnly(scan(main = mapOf("values-ru" to withZero)), "wallets: categories")
    }

    @Test
    fun `each language is held to its own categories`() {
        fun plural(vararg q: String) = ruXml.replace(Regex("<plurals name=\"wallets\">.*?</plurals>", RegexOption.DOT_MATCHES_ALL)) {
            "<plurals name=\"wallets\">" + q.joinToString("") { "<item quantity=\"$it\">%1\$d</item>" } + "</plurals>"
        }
        assertOnly(scan(main = mapOf("values-es" to plural("one", "many", "other"))))
        assertOnly(scan(main = mapOf("values-es" to plural("one", "other"))), "es needs [many, one, other]")
        assertOnly(scan(main = mapOf("values-pt-rPT" to plural("one", "many", "other"))))
        assertOnly(scan(main = mapOf("values-ar" to plural("zero", "one", "two", "few", "many", "other"))))
        assertOnly(scan(main = mapOf("values-ar" to plural("one", "two", "few", "many", "other"))), "ar needs")
        assertOnly(scan(main = mapOf("values-zh-rCN" to plural("other"))))
        assertOnly(scan(main = mapOf("values-ko" to plural("one", "other"))), "ko needs [other]")
        assertOnly(scan(main = mapOf("values-tr" to plural("one", "other"), "values-uk" to plural("one", "few", "many", "other"))))
    }

    @Test
    fun `a language the app does not have, words outside a locale, and one locale twice fail`() {
        assertOnly(scan(main = mapOf("values-de" to ruXml)), "de is not a language of the app")
        assertOnly(scan(main = mapOf("values-en" to ruXml)), "en is not a language of the app")
        assertOnly(scan(main = mapOf("values-night" to "<string name=\"plain\">Dark</string>")), "not a plain locale")
        assertOnly(scan(main = mapOf("values-ru-v26" to ruXml)), "not a plain locale")
        assertOnly(scan(main = mapOf("values-ru" to ruXml), debug = mapOf("values-ru" to ruXml)), "ru is also in")
        assertOnly(scan(main = mapOf("values-night" to "<color name=\"x\">#000</color>")))
    }

    @Test
    fun `the source's own plurals carry one and other`() {
        val source = sourceXml.replace(Regex("<item quantity=\"one\">.*?</item>"), "")
        assertOnly(scan(source = source), "plurals wallets: categories [other] in the source, want [one, other]")
    }
}
