package app.airnox.vault.crypto

/** The device's random source failed its health check, so no phrase was generated. Thrown only for this, so a
 * screen can say it. Generating anyway must never happen. */
class EntropyUnavailableException(message: String) : RuntimeException(message)
