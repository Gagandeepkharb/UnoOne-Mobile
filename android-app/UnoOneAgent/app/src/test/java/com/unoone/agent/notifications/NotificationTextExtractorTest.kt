package com.unoone.agent.notifications

import android.app.Notification
import android.os.Bundle
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Round 1 (2026-11-16): bundled MessagingStyle/InboxStyle notifications are no longer dropped. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NotificationTextExtractorTest {
    @Test fun `plain extras are used exactly as before`() {
        val e = Bundle().apply {
            putCharSequence(Notification.EXTRA_TITLE, "Amma"); putCharSequence(Notification.EXTRA_TEXT, "call me")
        }
        assertEquals(NotificationTextExtractor.Extracted("Amma", "call me"), NotificationTextExtractor.extract(e))
    }

    @Test fun `blank title and text fall back to the last messaging style message`() {
        val m1 = Bundle().apply { putCharSequence("text", "older"); putCharSequence("sender", "Rahul") }
        val m2 = Bundle().apply { putCharSequence("text", "Invoice due Friday"); putCharSequence("sender", "Accounts") }
        val e = Bundle().apply { putParcelableArray(Notification.EXTRA_MESSAGES, arrayOf(m1, m2)) }
        assertEquals(NotificationTextExtractor.Extracted("Accounts", "Invoice due Friday"), NotificationTextExtractor.extract(e))
    }

    @Test fun `conversation title and big text are honoured`() {
        val e = Bundle().apply {
            putCharSequence(Notification.EXTRA_CONVERSATION_TITLE, "Family group")
            putCharSequence(Notification.EXTRA_BIG_TEXT, "Dinner at 8")
        }
        assertEquals(NotificationTextExtractor.Extracted("Family group", "Dinner at 8"), NotificationTextExtractor.extract(e))
    }

    @Test fun `inbox style lines give the newest line`() {
        val e = Bundle().apply {
            putCharSequence(Notification.EXTRA_TITLE, "3 new messages")
            putCharSequenceArray(Notification.EXTRA_TEXT_LINES, arrayOf<CharSequence>("first", "second", "Electricity bill due"))
        }
        assertEquals("Electricity bill due", NotificationTextExtractor.extract(e).text)
    }

    @Test fun `a group summary with blank plain extras stays dropped - its children carry the messages`() {
        val child = Bundle().apply { putCharSequence("text", "Invoice due Friday"); putCharSequence("sender", "Accounts") }
        val e = Bundle().apply { putParcelableArray(Notification.EXTRA_MESSAGES, arrayOf(child)) }
        assertEquals(NotificationTextExtractor.Extracted("", ""), NotificationTextExtractor.extract(e, isGroupSummary = true))
        assertEquals("Invoice due Friday", NotificationTextExtractor.extract(e, isGroupSummary = false).text)
    }

    @Test fun `a group summary with plain extras is captured as before`() {
        val e = Bundle().apply {
            putCharSequence(Notification.EXTRA_TITLE, "Gmail"); putCharSequence(Notification.EXTRA_TEXT, "3 new messages")
        }
        assertEquals(NotificationTextExtractor.Extracted("Gmail", "3 new messages"),
            NotificationTextExtractor.extract(e, isGroupSummary = true))
    }

    @Test fun `nothing present yields blanks - nothing invented`() {
        assertEquals(NotificationTextExtractor.Extracted("", ""), NotificationTextExtractor.extract(Bundle()))
    }

    @Test fun `capture bounds are kept`() {
        val e = Bundle().apply {
            putCharSequence(Notification.EXTRA_TITLE, "t".repeat(500)); putCharSequence(Notification.EXTRA_TEXT, "x".repeat(900))
        }
        val out = NotificationTextExtractor.extract(e)
        assertEquals(160, out.title.length); assertEquals(300, out.text.length)
    }
}
