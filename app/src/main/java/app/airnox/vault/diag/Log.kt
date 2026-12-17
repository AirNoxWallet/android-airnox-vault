package app.airnox.vault.diag

import android.util.Log as Logcat
import app.airnox.vault.BuildConfig

/** The app's only way to logcat. Nothing secret is passed here in any build. */
internal object Log {
    fun i(tag: String, line: String) {
        if (BuildConfig.DEBUG) Logcat.i(tag, line)
    }

    fun d(tag: String, line: String) {
        if (BuildConfig.DEBUG) Logcat.d(tag, line)
    }

    fun w(tag: String, line: String) {
        Logcat.w(tag, if (BuildConfig.DEBUG) line else withoutIds(line))
    }

    /** [cause] with its trace in a debug build, by its type's name in a release. */
    fun e(tag: String, line: String, cause: Throwable) {
        if (BuildConfig.DEBUG) {
            Logcat.e(tag, line, cause)
        } else {
            Logcat.e(tag, withoutIds("$line: ${cause.javaClass.simpleName}"))
        }
    }
}

/** [line] with each word that could be an id, an address, a key or a hash, whole or cut short, replaced by `<id>`:
 * 10 or more letters and digits with a digit among them, 8 of hexadecimal, 32 of letters alone unless they end as
 * a Java exception's name does, and a Bluetooth address. */
internal fun withoutIds(line: String): String =
    WORD.replace(BLUETOOTH_ADDRESS.replace(line, HIDDEN)) { if (couldBeId(it.value)) HIDDEN else it.value }

private fun couldBeId(word: String): Boolean {
    val signs = word.filter { it.isLetterOrDigit() }
    if (signs.none { it.isDigit() }) {
        return signs.length >= LETTERS_ALONE && !word.endsWith("Exception") && !word.endsWith("Error")
    }
    return signs.length >= MIXED || signs.length >= HEX && signs.all { it.digitToIntOrNull(16) != null }
}

private const val HIDDEN = "<id>"
private const val MIXED = 10
private const val HEX = 8
private const val LETTERS_ALONE = 32

// With the two signs base64url has beside letters and digits; a UUID is one word.
private val WORD = Regex("[0-9A-Za-z_-]+")
private val BLUETOOTH_ADDRESS = Regex("[0-9A-Fa-f]{2}(?::[0-9A-Fa-f]{2}){5}")
