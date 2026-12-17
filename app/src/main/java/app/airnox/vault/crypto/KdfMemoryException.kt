package app.airnox.vault.crypto

/** Argon2id could not get the memory its cost asks for, so nothing was sealed or opened. Thrown from the JNI layer
 * for the core's KdfResourceError only. It says nothing about the password or the frame: it is this device at this
 * moment, so it is never counted as a wrong password and never a reason to archive a sealed document. */
class KdfMemoryException(message: String) : RuntimeException(message)
