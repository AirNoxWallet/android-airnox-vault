package app.airnox.vault.text

import androidx.annotation.PluralsRes
import androidx.annotation.StringRes

/** A message for a screen from outside a composition: [Words] and [Counted] are this app's sentences, resolved
 * when drawn; [Verbatim] is somebody else's text, shown as it is. */
sealed interface UiMessage {

    data class Words(@StringRes val id: Int, val args: List<Any> = emptyList()) : UiMessage

    /** OURS, a sentence that agrees with a [count]: a `<plurals>` resource, resolved for the count's plural
     * category in the screen's language. */
    data class Counted(@PluralsRes val id: Int, val count: Int, val args: List<Any> = listOf(count)) : UiMessage

    data class Verbatim(val text: String) : UiMessage

    companion object {
        /** Our words, with whatever the sentence names. */
        fun of(@StringRes id: Int, vararg args: Any): UiMessage = Words(id, args.toList())

        /** Our words for [count] things; it places the count unless [args] say otherwise. */
        fun counted(@PluralsRes id: Int, count: Int, vararg args: Any): UiMessage =
            Counted(id, count, if (args.isEmpty()) listOf(count) else args.toList())

        /** What a caught throwable says to the user. A [LinkRefused] is unwrapped, anything else falls back. It
         * takes the throwable and not its message, which cannot tell our words from the platform's. */
        fun ofRefusal(t: Throwable, fallback: UiMessage): UiMessage {
            if (t is LinkRefused) return t.refusal
            val own = t.message
            return if (isDiagnostic(t) || own.isNullOrBlank()) fallback else Verbatim(own)
        }

        /** Whether [t]'s message is a diagnostic rather than words for a person: an unchecked exception (the
         * `require` / `check` / `error` family, and every throw the JNI bridge makes), or one declared in this
         * app. */
        fun isDiagnostic(t: Throwable): Boolean =
            t is RuntimeException || t.javaClass.name.startsWith("app.airnox.vault.")

        /** [ofRefusal] with a string resource as the fallback. */
        fun ofRefusal(t: Throwable, @StringRes fallback: Int, vararg args: Any): UiMessage =
            ofRefusal(t, Words(fallback, args.toList()))
    }
}
