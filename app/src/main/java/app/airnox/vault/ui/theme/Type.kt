package app.airnox.vault.ui.theme

import android.graphics.Typeface
import android.util.TypedValue
import androidx.annotation.DimenRes
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.TextUnitType
import androidx.compose.ui.unit.em
import app.airnox.vault.R

/** Inter in its text cut: every role below the headings. One variable font, declared once per weight, each face
 * carrying its weight and the optical size as a variation ([Inter.textOpticalSize]). */
val AppFontFamily: FontFamily =
    interCut(Inter.textOpticalSize, FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold)

/** The screen title's family: its one weight in the cut of its size ([Inter.h1OpticalSize]). */
val H1FontFamily: FontFamily = interCut(Inter.h1OpticalSize, FontWeight.Light)

/** A dialog title's (light) and the SAS's (medium) family, in the cut of its size ([Inter.h2OpticalSize]). */
val H2FontFamily: FontFamily = interCut(Inter.h2OpticalSize, FontWeight.Light, FontWeight.Medium)

/** A sheet or card title's family: its one weight in the cut of its size ([Inter.titleOpticalSize]). */
val TitleFontFamily: FontFamily = interCut(Inter.titleOpticalSize, FontWeight.Normal)

/** Inter at [opticalSize] on its optical-size axis, one face per [weights], each the font's own instance. */
@OptIn(ExperimentalTextApi::class)
private fun interCut(opticalSize: Float, vararg weights: FontWeight): FontFamily = FontFamily(
    weights.map { weight ->
        Font(
            R.font.inter_variable,
            weight,
            variationSettings = FontVariation.Settings(
                FontVariation.weight(weight.weight),
                FontVariation.Setting(Inter.opticalSizeAxis, opticalSize),
            ),
        )
    },
)

/** Inter's OpenType settings: the optical size of each cut, and the features figures are set with. The token check
 * lets only this file choose a typeface, set a variation or name a feature, so a screen cannot bring a second face
 * back. */
object Inter {
    /** The variable font's optical-size axis. */
    val opticalSizeAxis = "opsz"

    /** That axis runs 14 (text) to 32 (Display). The text cut, for every role below the headings. */
    val textOpticalSize = 14f

    // A heading is set in the cut of its own size in sp, as a browser's automatic optical sizing sets it.

    /** The cut of the H1 (24 sp). */
    val h1OpticalSize = 24f

    /** The cut of the H2 (20 sp). */
    val h2OpticalSize = 20f

    /** The cut of the title (18 sp). */
    val titleOpticalSize = 18f

    /** Tabular figures (every digit one width, so columns hold) and the slashed zero (never read as an O). */
    val figureFeatures = "tnum, zero"
}

/** [this] style, set for figures: the values a person compares character by character (amounts, fees, addresses,
 * derivation paths, fingerprints, the SAS). Still Inter, never a monospace face: only the
 * figures change. */
fun TextStyle.figures(): TextStyle = copy(fontFeatureSettings = Inter.figureFeatures)

/** This face of the XML views' Inter family (`res/font/inter.xml`) at [weight], one of the weights the family
 * declares: for a view that draws part of its text heavier than its text appearance sets it. */
fun Typeface?.atWeight(weight: Int): Typeface = Typeface.create(this, weight, false)

/** An `sp` dimension resource as a [TextUnit], read as AUTHORED: the resource's own complex value, the number in
 * the XML with no density or font scale in it, which Compose scales once when it draws. */
@Composable
@ReadOnlyComposable
fun spResource(@DimenRes id: Int): TextUnit {
    val authored = TypedValue()
    LocalContext.current.resources.getValue(id, authored, /* resolveRefs = */ true)
    check(authored.type == TypedValue.TYPE_DIMENSION) {
        "spResource: not a dimension resource (type ${authored.type})"
    }
    val unit = authored.data and TypedValue.COMPLEX_UNIT_MASK
    // A dp value here would silently render at the wrong size on any phone whose font scale is not
    // 1, which is the failure this function exists to prevent.
    check(unit == TypedValue.COMPLEX_UNIT_SP) { "spResource: the type scale must be in sp, not unit $unit" }
    // The one place a TextUnit is made, from the authored dimension.
    return TextUnit(TypedValue.complexToFloat(authored.data), TextUnitType.Sp)
}

/** Letter spacing, minted from a tracking token. */
object Tracking {
    /** [value], a `tracking_*` token read with [floatResource], as letter spacing. */
    fun of(value: Float): TextUnit = value.em
}

/** The type scale. */
@Composable
@ReadOnlyComposable
fun airnoxTypography(): Typography = Typography(
    // Screen H1 (24 / 300, tight tracking, its own cut)
    headlineMedium = TextStyle(
        fontFamily = H1FontFamily,
        fontWeight = FontWeight.Light,
        fontSize = spResource(R.dimen.text_h1),
        lineHeight = spResource(R.dimen.line_h1),
        letterSpacing = Tracking.of(floatResource(R.dimen.tracking_tight)),
    ),
    // Dialog title (20 / 300, its own cut); the SAS sets medium ([sasDigits])
    headlineSmall = TextStyle(
        fontFamily = H2FontFamily,
        fontWeight = FontWeight.Light,
        fontSize = spResource(R.dimen.text_h2),
        lineHeight = spResource(R.dimen.line_h2),
        letterSpacing = Tracking.of(floatResource(R.dimen.tracking_close)),
    ),
    // Sheet and card title (18 / 400, its own cut)
    titleLarge = TextStyle(
        fontFamily = TitleFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = spResource(R.dimen.text_title),
        lineHeight = spResource(R.dimen.line_title),
        letterSpacing = Tracking.of(floatResource(R.dimen.tracking_snug)),
    ),
    // Row title (15 / 400)
    titleMedium = TextStyle(
        fontFamily = AppFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = spResource(R.dimen.text_title_s),
        lineHeight = spResource(R.dimen.line_title_s),
    ),
    bodyLarge = TextStyle(
        fontFamily = AppFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = spResource(R.dimen.text_body),
        lineHeight = spResource(R.dimen.line_body),
    ),
    bodyMedium = TextStyle(
        fontFamily = AppFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = spResource(R.dimen.text_body_s),
        lineHeight = spResource(R.dimen.line_body_s),
    ),
    // Buttons (500)
    labelLarge = TextStyle(
        fontFamily = AppFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = spResource(R.dimen.text_body),
        lineHeight = spResource(R.dimen.line_body_s),
    ),
    // Captions and labels (400)
    labelMedium = TextStyle(
        fontFamily = AppFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = spResource(R.dimen.text_label),
        lineHeight = spResource(R.dimen.line_label),
    ),
    // Micro: metadata (400); a caption (tracking_caps) or a tag (tracking_tag) sets medium and its tracking itself
    labelSmall = TextStyle(
        fontFamily = AppFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = spResource(R.dimen.text_micro),
        lineHeight = spResource(R.dimen.line_micro),
    ),
).inInterThroughout()

/** Material's own components read the slots the scale leaves out — a text field's floating label is `bodySmall`, a
 * tab's label `titleSmall` — and Material sets those in the system font. */
private fun Typography.inInterThroughout(): Typography = copy(
    displayLarge = displayLarge.copy(fontFamily = AppFontFamily),
    displayMedium = displayMedium.copy(fontFamily = AppFontFamily),
    displaySmall = displaySmall.copy(fontFamily = AppFontFamily),
    headlineLarge = headlineLarge.copy(fontFamily = AppFontFamily),
    titleSmall = titleSmall.copy(fontFamily = AppFontFamily),
    bodySmall = bodySmall.copy(fontFamily = AppFontFamily),
)

/** The header over a signing or verify item's rows: [Typography.titleMedium] in medium, so it is set apart from a
 * value by weight and not only by a size step (TextAppearance.AirNox.TitleS.Strong). */
val Typography.itemHeader: TextStyle get() = titleMedium.copy(fontWeight = FontWeight.Medium)

/** The characters of the pairing code: [Typography.headlineSmall] in figures and in medium, so what is compared
 * against a spoofed peer is not thin at its size. */
val Typography.sasDigits: TextStyle get() = headlineSmall.copy(fontWeight = FontWeight.Medium).figures()
