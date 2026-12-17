package app.airnox.vault.ui.notify

import app.airnox.vault.R
import app.airnox.vault.data.AutoLockPolicy
import app.airnox.vault.ui.session.HeldEnd
import app.airnox.vault.ui.session.HeldKind
import app.airnox.vault.ui.shell.AppPresence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a background request's notification says, when the notification permission is asked for and what the
 * session screen says about it, and when a request held while the app is away locks it instead. */
class RequestNoticeTest {

    @Test
    fun `a waiting request names only its kind and alerts`() {
        val sign = RequestNotices.held(HeldKind.SIGNATURE)
        val verify = RequestNotices.held(HeldKind.VERIFY)
        assertEquals(R.string.notify_request_sign_title, sign.title)
        assertEquals(R.string.notify_request_verify_title, verify.title)
        assertEquals(R.string.notify_request_body, sign.body)
        assertEquals(R.string.notify_request_body, verify.body)
        assertTrue(sign.alerting)
        assertTrue(verify.alerting)
        assertNotEquals(RequestNotices.id(HeldKind.SIGNATURE), RequestNotices.id(HeldKind.VERIFY))
    }

    @Test
    fun `an end for time or a lock leaves a quiet notice, any other end none`() {
        val declined = RequestNotices.ended(HeldKind.SIGNATURE, HeldEnd.TIMED_OUT)!!
        assertEquals(R.string.notify_declined_sign_title, declined.title)
        assertEquals(R.string.notify_declined_body, declined.body)
        assertFalse(declined.alerting)
        val cancelled = RequestNotices.ended(HeldKind.VERIFY, HeldEnd.TIMED_OUT)!!
        assertEquals(R.string.notify_declined_verify_title, cancelled.title)
        assertFalse(cancelled.alerting)
        val locked = RequestNotices.ended(HeldKind.VERIFY, HeldEnd.LOCKED)!!
        assertEquals(R.string.notify_locked_title, locked.title)
        assertEquals(R.string.notify_locked_body, locked.body)
        assertFalse(locked.alerting)
        assertNull(RequestNotices.ended(HeldKind.SIGNATURE, HeldEnd.CLOSED))
    }

    @Test
    fun `the lock-screen line of each notice says what it is about, nothing more`() {
        assertEquals(R.string.notify_request_public_body, RequestNotices.held(HeldKind.SIGNATURE).publicBody)
        assertEquals(R.string.notify_request_public_body, RequestNotices.held(HeldKind.VERIFY).publicBody)
        assertEquals(
            R.string.notify_declined_public_body,
            RequestNotices.ended(HeldKind.SIGNATURE, HeldEnd.TIMED_OUT)!!.publicBody,
        )
        assertEquals(
            R.string.notify_declined_public_body,
            RequestNotices.ended(HeldKind.VERIFY, HeldEnd.TIMED_OUT)!!.publicBody,
        )
        assertEquals(R.string.notify_locked_public_body, RequestNotices.ended(HeldKind.VERIFY, HeldEnd.LOCKED)!!.publicBody)
    }

    @Test
    fun `the link notice says linked only while a desktop is connected`() {
        assertEquals(R.string.notify_link_title to R.string.notify_link_body, LinkService.words(linked = true))
        assertEquals(
            R.string.notify_link_waiting_title to R.string.notify_link_waiting_body,
            LinkService.words(linked = false),
        )
    }

    @Test
    fun `the permission is asked once, only where it exists and is not held`() {
        assertTrue(NotificationAsk.shouldAsk(33, granted = false, asked = false))
        assertFalse("below Android 13 there is nothing to ask", NotificationAsk.shouldAsk(32, false, false))
        assertFalse("held already", NotificationAsk.shouldAsk(34, granted = true, asked = false))
        assertFalse("asked before", NotificationAsk.shouldAsk(34, granted = false, asked = true))
        assertFalse("the stored answer has not loaded", NotificationAsk.shouldAsk(34, granted = false, asked = null))
    }

    @Test
    fun `the screen gives the rationale while asking and the cost while they are off`() {
        assertEquals(R.string.session_notifications_rationale, NotificationAsk.line(asking = true, canPost = false))
        assertEquals(R.string.session_notifications_rationale, NotificationAsk.line(asking = true, canPost = true))
        assertEquals(R.string.session_notifications_off, NotificationAsk.line(asking = false, canPost = false))
        assertNull(NotificationAsk.line(asking = false, canPost = true))
    }

    @Test
    fun `a request held while away locks once the auto-lock time has passed`() {
        val away = 1_000_000L
        assertFalse(AppPresence.lockDue(false, away, AutoLockPolicy.AFTER_1_MIN, away + 59_999L))
        assertTrue(AppPresence.lockDue(false, away, AutoLockPolicy.AFTER_1_MIN, away + 60_000L))
        assertTrue(AppPresence.lockDue(false, away, AutoLockPolicy.IMMEDIATELY, away))
        assertFalse("in front, the lock is the host's on return", AppPresence.lockDue(true, away, AutoLockPolicy.IMMEDIATELY, away))
        assertFalse("nothing was open when it left", AppPresence.lockDue(false, 0L, AutoLockPolicy.IMMEDIATELY, away))
        assertFalse("the policy has not loaded", AppPresence.lockDue(false, away, null, away + 600_000L))
        assertFalse(AppPresence.lockDue(false, away, AutoLockPolicy.MANUAL, away + 3_600_000L))
    }
}
