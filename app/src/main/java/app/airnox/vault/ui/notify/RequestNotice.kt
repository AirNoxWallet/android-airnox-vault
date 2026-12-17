package app.airnox.vault.ui.notify

import androidx.annotation.StringRes
import app.airnox.vault.R
import app.airnox.vault.ui.session.HeldEnd
import app.airnox.vault.ui.session.HeldKind

/** The words of one request notification, the line its public (lock-screen) version shows, and whether it may
 * alert (sound, heads-up). Never a transaction's detail, and the public line says no more than that the notice is
 * about. */
internal data class RequestNotice(
    @StringRes val title: Int,
    @StringRes val body: Int,
    @StringRes val publicBody: Int,
    val alerting: Boolean,
)

/** What a held request's notification says while it waits, and after it ended; toolkit-free, so a JVM test pins it. */
internal object RequestNotices {
    /** One notification slot per kind: a later notice for the same kind replaces the earlier one. */
    const val ID_SIGNATURE = 0x5101
    const val ID_VERIFY = 0x5102

    fun id(kind: HeldKind): Int = if (kind == HeldKind.SIGNATURE) ID_SIGNATURE else ID_VERIFY

    /** The request is waiting to be opened. */
    fun held(kind: HeldKind): RequestNotice = RequestNotice(
        title = if (kind == HeldKind.SIGNATURE) R.string.notify_request_sign_title else R.string.notify_request_verify_title,
        body = R.string.notify_request_body,
        publicBody = R.string.notify_request_public_body,
        alerting = true,
    )

    /** What replaces the waiting notice when the request ended for [why]; null when nothing is owed (it was closed). */
    fun ended(kind: HeldKind, why: HeldEnd): RequestNotice? = when (why) {
        HeldEnd.TIMED_OUT -> RequestNotice(
            title = if (kind == HeldKind.SIGNATURE) R.string.notify_declined_sign_title else R.string.notify_declined_verify_title,
            body = R.string.notify_declined_body,
            publicBody = R.string.notify_declined_public_body,
            alerting = false,
        )
        HeldEnd.LOCKED -> RequestNotice(
            title = R.string.notify_locked_title,
            body = R.string.notify_locked_body,
            publicBody = R.string.notify_locked_public_body,
            alerting = false,
        )
        HeldEnd.CLOSED -> null
    }
}
