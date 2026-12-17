package app.airnox.vault.text

/** A refusal this app worded, raised where the failure path is an exception. [refusal] is what the user reads;
 * [Exception.message] stays a diagnostic. */
class LinkRefused(val refusal: UiMessage) : Exception("link refused: $refusal")
