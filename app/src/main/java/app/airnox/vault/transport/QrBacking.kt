package app.airnox.vault.transport

import androidx.annotation.StringRes
import app.airnox.vault.R

/** How bright the LIGHT field of a displayed symbol is painted. A DISPLAY property only: the plane a decoder reads
 * is always full-range ([QrRaster]). */
enum class QrBacking(
    /** Luminance the light field is painted at, 0..255. */
    val light: Int,
    /** What the picker calls this step. */
    @StringRes val label: Int,
) {
    /** Plain white. The default, and right whenever the camera is not fighting the panel. */
    WHITE(0xFF, R.string.settings_qr_backing_normal),

    /** A first step down, for a camera that blooms on white but still reads a bright field. */
    SOFT(0xD0, R.string.settings_qr_backing_soft),

    /** The dimmest step, for a close-up camera against a bright panel. */
    DIM(0xA8, R.string.settings_qr_backing_dim);

    companion object {
        /** The persisted / restored value; an unknown or absent name falls back to the default. */
        fun fromName(name: String?): QrBacking = entries.firstOrNull { it.name == name } ?: WHITE
    }
}
