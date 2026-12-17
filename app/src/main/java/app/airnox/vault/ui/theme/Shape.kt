package app.airnox.vault.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.res.dimensionResource
import app.airnox.vault.R

/** The Material shape slots, over the shape ladder in `res/values/dimens.xml`. */
@Composable
@ReadOnlyComposable
fun airnoxShapes(): Shapes = Shapes(
    extraSmall = RoundedCornerShape(dimensionResource(R.dimen.shape_extra_small)),
    small = RoundedCornerShape(dimensionResource(R.dimen.shape_small)),
    medium = RoundedCornerShape(dimensionResource(R.dimen.shape_medium)),
    large = RoundedCornerShape(dimensionResource(R.dimen.shape_large)),
    extraLarge = RoundedCornerShape(dimensionResource(R.dimen.shape_extra_large)),
)
