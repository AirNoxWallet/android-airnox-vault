package app.airnox.vault.ui.components

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper

/** The activity this context is, or wraps; null when it wraps none. */
internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
