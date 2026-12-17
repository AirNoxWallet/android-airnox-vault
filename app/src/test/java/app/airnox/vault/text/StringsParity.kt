package app.airnox.vault.text

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

/** Compares every translation with the English source: the same translatable keys, the same placeholders per key,
 * and each plural in every CLDR category of its language. An empty list is a clean tree. */
internal object StringsParity {

    /** A format placeholder: its argument position and its conversion (`s`, `d`, `tY`...). */
    data class Slot(val position: Int, val conversion: String)

    /** One directory's words. Plural and array items keep their own placeholder sets. */
    data class StringSet(
        val strings: Map<String, Set<Slot>> = emptyMap(),
        val plurals: Map<String, Map<String, Set<Slot>>> = emptyMap(),
        val arrays: Map<String, List<Set<Slot>>> = emptyMap(),
        val untranslatable: Set<String> = emptySet(),
    ) {
        val translatableKeys: Set<String> get() = strings.keys + plurals.keys + arrays.keys

        operator fun plus(other: StringSet) = StringSet(
            strings + other.strings,
            plurals + other.plurals,
            arrays + other.arrays,
            untranslatable + other.untranslatable,
        )
    }

    /** The English source's plural categories, and those of each shipped language (CLDR). */
    const val SOURCE = "en"
    val CATEGORIES: Map<String, Set<String>> = mapOf(
        SOURCE to setOf("one", "other"),
        "hi" to setOf("one", "other"),
        "tr" to setOf("one", "other"),
        "ru" to setOf("one", "few", "many", "other"),
        "uk" to setOf("one", "few", "many", "other"),
        "es" to setOf("one", "many", "other"),
        "fr" to setOf("one", "many", "other"),
        "pt" to setOf("one", "many", "other"),
        "pt-rPT" to setOf("one", "many", "other"),
        "ar" to setOf("zero", "one", "two", "few", "many", "other"),
        "ko" to setOf("other"),
        "vi" to setOf("other"),
        "zh-rCN" to setOf("other"),
    )

    private val PLACEHOLDER = Regex("""%(?:(\d+)\$)?[-#+ 0,(<]*\d*(?:\.\d+)?([tT]?[a-zA-Z%])""")
    private val LOCALE_QUALIFIER = Regex("""[a-z]{2,3}(?:-r[A-Z]{2})?""")

    /** The placeholders of [text] as `String.format` reads them; `%%` and `%n` are not arguments. */
    fun slots(text: String): Set<Slot> {
        var next = 1
        return PLACEHOLDER.findAll(text).mapNotNull { m ->
            val conversion = m.groupValues[2]
            if (conversion == "%" || conversion == "n") return@mapNotNull null
            Slot(m.groupValues[1].toIntOrNull() ?: next++, conversion)
        }.toSet()
    }

    /** Parses one resources file. A `formatted="false"` string has no placeholders. */
    fun parse(file: File): StringSet {
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(file)
        val strings = mutableMapOf<String, Set<Slot>>()
        val plurals = mutableMapOf<String, Map<String, Set<Slot>>>()
        val arrays = mutableMapOf<String, List<Set<Slot>>>()
        val untranslatable = mutableSetOf<String>()
        val children = doc.documentElement.childNodes
        for (i in 0 until children.length) {
            val e = children.item(i) as? Element ?: continue
            val name = e.getAttribute("name")
            if (e.getAttribute("translatable") == "false") {
                if (e.tagName in setOf("string", "plurals", "string-array")) untranslatable += name
                continue
            }
            val read = { el: Element -> if (el.getAttribute("formatted") == "false") emptySet() else slots(el.textContent) }
            when (e.tagName) {
                "string" -> strings[name] = read(e)
                "plurals" -> plurals[name] = items(e).associate { it.getAttribute("quantity") to read(it) }
                "string-array" -> arrays[name] = items(e).map { if (e.getAttribute("formatted") == "false") emptySet() else read(it) }
            }
        }
        return StringSet(strings, plurals, arrays, untranslatable)
    }

    private fun items(e: Element): List<Element> {
        val nodes = e.getElementsByTagName("item")
        return (0 until nodes.length).map { nodes.item(it) as Element }
    }

    /** The locale of a `values*` directory name: "" for the source, "pt-rPT" for `values-pt-rPT`, else null. */
    fun localeOf(dirName: String): String? = when {
        dirName == "values" -> ""
        !dirName.startsWith("values-") -> null
        else -> dirName.removePrefix("values-").takeIf { LOCALE_QUALIFIER.matches(it) }
    }

    /** Every finding across the `res` directories in [resRoots] (one per source set). */
    fun scan(resRoots: List<File>): List<String> {
        val findings = mutableListOf<String>()
        var source = StringSet()
        val locales = mutableMapOf<String, Pair<File, StringSet>>()
        for (root in resRoots) {
            val dirs = root.listFiles { f -> f.isDirectory && f.name.startsWith("values") }.orEmpty().sortedBy { it.name }
            for (dir in dirs) {
                val words = dir.listFiles { f -> f.name.endsWith(".xml") }.orEmpty().sortedBy { it.name }
                    .map(::parse).fold(StringSet(), StringSet::plus)
                if (words.translatableKeys.isEmpty() && words.untranslatable.isEmpty()) continue
                val locale = localeOf(dir.name)
                when {
                    locale == null -> findings += "$dir: words in a directory that is not a plain locale"
                    locale.isEmpty() -> source += words
                    locale !in CATEGORIES || locale == SOURCE -> findings += "$dir: $locale is not a language of the app"
                    locale in locales -> findings += "$dir: $locale is also in ${locales.getValue(locale).first}"
                    else -> locales[locale] = dir to words
                }
            }
        }
        findings += sourceFindings(source)
        for ((locale, entry) in locales.toSortedMap()) findings += findings(source, locale, entry.second).map { "${entry.first}: $it" }
        return findings
    }

    /** The source's own plurals carry exactly the English categories. */
    fun sourceFindings(source: StringSet): List<String> = source.plurals.mapNotNull { (name, items) ->
        val want = CATEGORIES.getValue(SOURCE)
        if (items.keys != want) "plurals $name: categories ${items.keys.sorted()} in the source, want ${want.sorted()}" else null
    }

    /** One locale against the source: keys, placeholders, plural categories. */
    fun findings(source: StringSet, locale: String, t: StringSet): List<String> {
        val out = mutableListOf<String>()
        for (key in (source.translatableKeys - t.translatableKeys).sorted()) out += "$key: missing"
        for (key in (t.translatableKeys - source.translatableKeys).sorted()) {
            out += if (key in source.untranslatable) "$key: translates an untranslatable string" else "$key: not in the source"
        }
        for (key in t.untranslatable.sorted()) out += "$key: an untranslatable string in a locale"
        for ((key, slots) in t.strings) {
            val want = source.strings[key] ?: continue
            if (slots != want) out += "$key: placeholders $slots, the source has $want"
        }
        val categories = CATEGORIES.getValue(locale)
        for ((key, items) in t.plurals) {
            val want = source.plurals[key]?.get("other") ?: continue
            if (items.keys != categories) out += "$key: categories ${items.keys.sorted()}, $locale needs ${categories.sorted()}"
            for ((quantity, slots) in items) {
                if (slots != want) out += "$key[$quantity]: placeholders $slots, the source has $want"
            }
        }
        for ((key, items) in t.arrays) {
            val want = source.arrays[key] ?: continue
            if (items != want) out += "$key: items $items, the source has $want"
        }
        return out
    }
}
