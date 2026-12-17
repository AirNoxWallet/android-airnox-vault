package app.airnox.vault.data

import app.airnox.vault.device.SessionParams

/** How long each frame of an animated code on this phone stays on screen. A value is clamped when read as well as
 * when written: a 0 ms frame would spin the loop with no pause. */
object QrFrameTime {
    const val MIN_MS: Long = 100L
    const val MAX_MS: Long = 2_000L

    /** The settings control's step. Not a grid a stored value must sit on: only the range is a contract. */
    const val STEP_MS: Long = 50L

    /** What a phone that never touched the setting runs at. */
    val DEFAULT_MS: Long = SessionParams.QR_TICK_MS

    /** [ms] moved into [MIN_MS]..[MAX_MS]. */
    fun clamp(ms: Long): Long = ms.coerceIn(MIN_MS, MAX_MS)

    /** [ms] moved to the control's nearest step inside the range (a half step goes up); the slider's grid. */
    fun snap(ms: Long): Long = clamp(MIN_MS + Math.round((clamp(ms) - MIN_MS).toDouble() / STEP_MS) * STEP_MS)

    /** The stored value as the flows read it: absent is the default, present is clamped. */
    fun fromStored(stored: Long?): Long = stored?.let(::clamp) ?: DEFAULT_MS
}
