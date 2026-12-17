package app.airnox.vault.ui.components

import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import app.airnox.vault.text.UiMessage

/** The sentence a [UiMessage] reads as, resolved where resources exist. This is the whole of the seam: everything
 * above it decides WHICH message, and only here — inside a composition — does it become words. */
@Composable
fun UiMessage.text(): String = when (this) {
    // A message a sentence places is resolved first, so the sentence never shows a message object's own spelling.
    is UiMessage.Words -> stringResource(id, *args.map { if (it is UiMessage) it.text() else it }.toTypedArray())
    is UiMessage.Counted -> pluralStringResource(id, count, *args.map { if (it is UiMessage) it.text() else it }.toTypedArray())
    is UiMessage.Verbatim -> text
}

/** The same sentence resolved from [resources], for a view. */
fun UiMessage.text(resources: Resources): String = when (this) {
    is UiMessage.Words -> resources.getString(id, *args.map { it.placed(resources) }.toTypedArray())
    is UiMessage.Counted -> resources.getQuantityString(id, count, *args.map { it.placed(resources) }.toTypedArray())
    is UiMessage.Verbatim -> text
}

// A message a sentence places is resolved first, as above.
private fun Any.placed(resources: Resources): Any = if (this is UiMessage) text(resources) else this
