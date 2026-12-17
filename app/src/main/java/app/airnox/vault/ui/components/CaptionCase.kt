package app.airnox.vault.ui.components

import java.util.Locale

/** [text] in capitals by the case rules of [locale], the language the text was written in: Turkish `i` becomes
 * `İ`, not `I`. */
fun captionCase(text: String, locale: Locale): String = text.uppercase(locale)
