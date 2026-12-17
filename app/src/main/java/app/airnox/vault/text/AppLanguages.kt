package app.airnox.vault.text

import androidx.annotation.StringRes
import app.airnox.vault.R
import java.util.Locale

/** The languages the person can choose for the app, derived from what the build carries: the tags of the build's
 * locale config, never a list kept by hand, so a language directory that comes into a build comes into the list
 * with no change here. */
object AppLanguages {

    /** The choices for [carried], the build's locale tags: each once in its canonical form, sorted, without the
     * pseudolocales (`en-XA`, `ar-XB`, which a debug build fakes and nobody reads) or an undetermined tag (an
     * empty one reads as undetermined). */
    fun choices(carried: List<String>): List<String> =
        carried.map(::canonical).filter { it != UNDETERMINED && !isPseudo(it) }.distinct().sorted()

    /** Whether [tag] is one of Android's pseudolocales: a fake region, XA (accented) or XB (mirrored). */
    fun isPseudo(tag: String): Boolean = Locale.forLanguageTag(tag).country in PSEUDO_REGIONS

    /** The string naming [tag] in its own language: its own, or else its language's when that one is named without
     * a region (`pt-BR` is `pt`); null for a tag none names (`zh-TW`: the Chinese one is Simplified only). */
    @StringRes
    fun nameOf(tag: String): Int? {
        val canonical = canonical(tag)
        return NAMES[canonical] ?: NAMES[Locale.forLanguageTag(canonical).language]
    }

    /** The platform's name of [tag] in [tag] itself, its first letter a capital by that language's rules. */
    fun platformName(tag: String): String {
        val locale = Locale.forLanguageTag(tag)
        return locale.getDisplayName(locale).replaceFirstChar { it.titlecase(locale) }
    }

    private fun canonical(tag: String): String = Locale.forLanguageTag(tag.trim()).toLanguageTag()

    private const val UNDETERMINED = "und"
    private val PSEUDO_REGIONS = setOf("XA", "XB")

    // English and the translations the app may carry, by tag; a region only where the language has two.
    private val NAMES = mapOf(
        "en" to R.string.language_name_en,
        "ru" to R.string.language_name_ru,
        "uk" to R.string.language_name_uk,
        "es" to R.string.language_name_es,
        "pt" to R.string.language_name_pt,
        "pt-PT" to R.string.language_name_pt_pt,
        "fr" to R.string.language_name_fr,
        "tr" to R.string.language_name_tr,
        "ar" to R.string.language_name_ar,
        "hi" to R.string.language_name_hi,
        "vi" to R.string.language_name_vi,
        "ko" to R.string.language_name_ko,
        "zh-CN" to R.string.language_name_zh_cn,
    )
}
