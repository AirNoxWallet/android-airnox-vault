package app.airnox.vault.text

import android.content.Context
import app.airnox.vault.R
import org.xmlpull.v1.XmlPullParser

/** The language tags this build carries: the locale config the build writes from the variant's own `values-<lang>`
 * directories (`generateLocaleConfig`), the same file Android 13 and newer list in the app's language setting. */
object CarriedLocales {

    /** Each `<locale android:name>` of the config, in its order; the build always writes the unqualified language. */
    fun of(context: Context): List<String> {
        val tags = mutableListOf<String>()
        context.resources.getXml(R.xml._generated_res_locale_config).use { parser ->
            while (parser.next() != XmlPullParser.END_DOCUMENT) {
                if (parser.eventType == XmlPullParser.START_TAG && parser.name == LOCALE) {
                    parser.getAttributeValue(ANDROID_NS, NAME)?.let(tags::add)
                }
            }
        }
        return tags
    }

    private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
    private const val LOCALE = "locale"
    private const val NAME = "name"
}
