package app.airnox.vault.ui.theme

import androidx.annotation.DimenRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.res.ResourcesCompat
import app.airnox.vault.R

/** A float dimension resource. Compose has no `floatResource`, so this is the missing half. */
@Composable
@ReadOnlyComposable
fun floatResource(@DimenRes id: Int): Float =
    ResourcesCompat.getFloat(LocalContext.current.resources, id)

/** How strongly a role is applied, from `res/values/alphas.xml`. */
object Alpha {
    val washAccent: Float @Composable @ReadOnlyComposable get() = floatResource(R.dimen.wash_accent)
    val washNotice: Float @Composable @ReadOnlyComposable get() = floatResource(R.dimen.wash_notice)
    val washSelected: Float
        @Composable @ReadOnlyComposable get() = floatResource(R.dimen.wash_selected)

    val emphasisRail: Float
        @Composable @ReadOnlyComposable get() = floatResource(R.dimen.emphasis_rail)
}
