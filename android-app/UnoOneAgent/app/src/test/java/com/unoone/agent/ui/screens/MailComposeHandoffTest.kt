package com.unoone.agent.ui.screens

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE, application = Application::class)
class MailComposeHandoffTest {
    private val draft = MailDraft("a+work@example.org", "Budget & travel", "Check #1\nNext line")
    private val target = "example.mail"

    @Test fun plainDraftIsPackageScopedMailtoWithoutFileOrGrant() {
        val intent = draft.handoffIntent(target)
        assertEquals(Intent.ACTION_SENDTO, intent.action)
        assertEquals(target, intent.`package`)
        assertEquals("mailto", intent.data?.scheme)
        assertEquals(draft.to, intent.data?.schemeSpecificPart)
        assertArrayEquals(arrayOf(draft.to), intent.getStringArrayExtra(Intent.EXTRA_EMAIL))
        assertEquals(draft.subject, intent.getStringExtra(Intent.EXTRA_SUBJECT))
        assertEquals(draft.body, intent.getStringExtra(Intent.EXTRA_TEXT))
        assertNull(intent.clipData)
        assertFalse(intent.hasExtra(Intent.EXTRA_STREAM))
        assertEquals(0, intent.flags)
    }

    @Test fun attachmentIsExactlyOneContentUriWithOnlyTemporaryReadAccess() {
        val uri = "content://documents.example/document/123".toUri()
        val intent = draft.copy(attachment = MailAttachment(uri, "report.pdf", "application/pdf")).handoffIntent(target)
        assertEquals(Intent.ACTION_SEND, intent.action)
        assertEquals(target, intent.`package`)
        assertEquals("application/pdf", intent.type)
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, intent.flags)
        assertEquals(1, intent.clipData?.itemCount)
        assertEquals(uri, intent.clipData?.getItemAt(0)?.uri)
        assertEquals(uri, intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
        assertArrayEquals(arrayOf(draft.to), intent.getStringArrayExtra(Intent.EXTRA_EMAIL))
        assertEquals(draft.subject, intent.getStringExtra(Intent.EXTRA_SUBJECT))
        assertEquals(draft.body, intent.getStringExtra(Intent.EXTRA_TEXT))
    }

    @Test fun invalidHeadersAndUnsafeTargetsFailClosed() {
        listOf("", "a@b", "a@b.com,other@c.org", "a@b.org?bcc=x", "a@b.org\r\nBcc: x", "a%0a@b.org").forEach {
            assertNotNull(draft.copy(to = it).error())
        }
        assertNotNull(draft.copy(subject = "Hi\nBcc: x").error())
        assertNotNull(draft.copy(body = " ").error())
        assertNotNull(draft.copy(body = "a".repeat(32001)).error())
        assertThrows(IllegalArgumentException::class.java) { draft.handoffIntent("") }
        listOf("file:///private", "https://example.org", "content:///no-authority").forEach {
            assertThrows(IllegalArgumentException::class.java) {
                draft.copy(attachment = MailAttachment(it.toUri(), "test", "text/plain")).handoffIntent(target)
            }
        }
    }

    @Test fun staleReviewCannotAuthorizeAnEditedStoppedDisabledOrBackgroundDraft() {
        val review = MailReview(draft, 7, emptyList())
        assertTrue(review.valid(draft, 7, true, true))
        assertFalse(review.valid(draft.copy(body = "changed"), 7, true, true))
        assertFalse(review.valid(draft, 8, true, true))
        assertFalse(review.valid(draft, 7, false, true))
        assertFalse(review.valid(draft, 7, true, false))
    }
}
