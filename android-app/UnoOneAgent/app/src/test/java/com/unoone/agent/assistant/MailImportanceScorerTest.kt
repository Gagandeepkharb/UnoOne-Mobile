package com.unoone.agent.assistant

import org.junit.Assert.*
import org.junit.Test

/**
 * Pure JVM battery for the D2 "What matters today" importance scorer: deterministic
 * word-driven ranking with an honest one-phrase reason on every scored item, hard recency
 * windows, and no invention of any kind (nothing is scored that is not in the text).
 */
class MailImportanceScorerTest {
    // Round 1 (2026-11-16): `now` used to be the fixed instant 1_700_000_000_000 (22:13 UTC =
    // 03:43 IST). "now + 2h" then crossed midnight in UTC but not in Asia/Kolkata, so the
    // rank test passed in a UTC build environment and FAILED in the owner's own timezone.
    // "Due today / due soon" are local-wall-clock notions, so the test clock is now a
    // local-wall-clock 23:00: +2h crosses local midnight in every timezone.
    private val now: Long = localClock(23)

    private fun localClock(hour: Int): Long {
        val cal = java.util.Calendar.getInstance()
        cal.set(2023, java.util.Calendar.NOVEMBER, 14, hour, 0, 0)
        cal.set(java.util.Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }

    @Test fun `two hours ahead is due today in the morning and due soon across local midnight`() {
        fun reason(at: Long) = MailImportanceScorer.score(MailImportanceScorer.Item(
            MailImportanceScorer.CHANNEL_REMINDER, "pay bill", "pay bill",
            postedAt = at, dueAt = at + 2 * 60L * 60_000L), at)!!.reason
        assertEquals("due today", reason(localClock(10)))
        assertEquals("due soon", reason(localClock(23)))
    }

    private fun gmail(
        text: String,
        ageHours: Long = 1,
        sender: String = "Electricity bill",
    ) = MailImportanceScorer.Item(
        MailImportanceScorer.CHANNEL_GMAIL, sender, text,
        postedAt = now - ageHours * 60L * 60_000L)

    @Test fun `deadline word scores with the deadline reason`() {
        val scored = MailImportanceScorer.score(gmail("Submit your documents today. Deadline is near."), now)!!
        assertEquals("deadline word", scored.reason)
        assertEquals("Electricity bill", scored.heading)
    }

    @Test fun `today mention scores with the today reason`() {
        val scored = MailImportanceScorer.score(gmail("Your booking is scheduled today."), now)!!
        assertEquals("today", scored.reason)
    }

    @Test fun `payment word scores with the payment reason`() {
        val scored = MailImportanceScorer.score(gmail("Your unpaid invoice is attached."), now)!!
        assertEquals("payment word", scored.reason)
    }

    @Test fun `small talk never scores - nothing is promoted without substance`() {
        // Neutral sender too: a heading like "Electricity bill" CARRIES substance (payment word),
        // so only a no-substance sender + no-substance body honestly scores null.
        assertNull(MailImportanceScorer.score(
            gmail("Hi how are you doing these days", sender = "A friend"), now))
    }

    @Test fun `stale gmail falls out of the window`() {
        assertNull(MailImportanceScorer.score(
            gmail("Deadline in here", ageHours = MailImportanceScorer.GMAIL_MAX_AGE_HOURS + 1), now))
    }

    @Test fun `calendar item within the window scores as scheduled`() {
        val item = MailImportanceScorer.Item(
            MailImportanceScorer.CHANNEL_CALENDAR, "Dentist", "at the clinic",
            postedAt = now - 60_000L)
        val scored = MailImportanceScorer.score(item, now)!!
        assertEquals("scheduled", scored.reason)
        assertTrue(scored.score >= MailImportanceScorer.CALENDAR_FALLBACK_SCORE)
    }

    @Test fun `calendar today mention beats the scheduled fallback`() {
        val today = MailImportanceScorer.Item(
            MailImportanceScorer.CHANNEL_CALENDAR, "Dentist", "Today 3:00 PM",
            postedAt = now - 60_000L)
        assertEquals("today", MailImportanceScorer.score(today, now)!!.reason)
    }

    @Test fun `stale calendar falls out of the window`() {
        val stale = MailImportanceScorer.Item(
            MailImportanceScorer.CHANNEL_CALENDAR, "Dentist", "Today 3:00 PM",
            postedAt = now - (MailImportanceScorer.CALENDAR_MAX_AGE_HOURS + 1) * 60L * 60_000L)
        assertNull(MailImportanceScorer.score(stale, now))
    }

    @Test fun `reminder due now today scores as due today`() {
        val item = MailImportanceScorer.Item(
            MailImportanceScorer.CHANNEL_REMINDER, "pay the fee", "pay the fee",
            postedAt = now, dueAt = now)
        assertEquals("due today", MailImportanceScorer.score(item, now)!!.reason)
    }

    @Test fun `overdue reminder scores highest and outside the overdue window it stops`() {
        val overdue = MailImportanceScorer.Item(
            MailImportanceScorer.CHANNEL_REMINDER, "pay the fee", "pay the fee",
            postedAt = now, dueAt = now - 60_000L)
        assertEquals("overdue", MailImportanceScorer.score(overdue, now)!!.reason)
        val ancient = overdue.copy(dueAt = now - (MailImportanceScorer.REMINDER_OVERDUE_MAX_DAYS + 1) * 24 * 60L * 60_000L)
        assertNull(MailImportanceScorer.score(ancient, now))
    }

    @Test fun `far-future reminder is not scored - no false mattering`() {
        val far = MailImportanceScorer.Item(
            MailImportanceScorer.CHANNEL_REMINDER, "renew passport", "renew passport",
            postedAt = now, dueAt = now + 30L * 24 * 60L * 60_000L)
        assertNull(MailImportanceScorer.score(far, now))
    }

    @Test fun `rank is deterministic - score desc then input order, capped`() {
        val ranked = MailImportanceScorer.rank(listOf(
            gmail("Totally casual message, nothing here"),       // never scored
            gmail("Deadline for the application", ageHours = 2), // 20
            MailImportanceScorer.Item(MailImportanceScorer.CHANNEL_REMINDER, "pay bill", "pay bill",
                postedAt = now, dueAt = now + 2 * 60L * 60_000L), // ~38
            gmail("Your booking is scheduled today", ageHours = 3), // 35
            MailImportanceScorer.Item(MailImportanceScorer.CHANNEL_REMINDER, "old fee", "old fee",
                postedAt = now, dueAt = now - 60_000L),           // 60
        ), now, maxItems = 3)
        assertEquals(3, ranked.size)
        assertEquals("overdue", ranked[0].reason)
        assertEquals("due soon", ranked[1].reason)
        assertEquals("today", ranked[2].reason)
    }

    @Test fun `empty input ranks empty - nothing invented`() {
        assertTrue(MailImportanceScorer.rank(emptyList(), now).isEmpty())
    }

    @Test fun `snippets and headings clip to the digest bounds`() {
        val long = "x".repeat(2_000)
        val longSender = "s".repeat(300)
        val item = MailImportanceScorer.Item(
            MailImportanceScorer.CHANNEL_GMAIL, longSender, "Deadline. $long",
            postedAt = now - 60_000L)
        val ranked = MailImportanceScorer.rank(listOf(item), now)
        assertEquals(DigestPolicy.MAX_SNIPPET, ranked.single().snippet.length)
        assertEquals(DigestPolicy.MAX_SENDER, ranked.single().heading.length)
    }

    @Test fun `unknown channel scores nothing`() {
        val item = MailImportanceScorer.Item("whatsapp", "Amma", "hello", postedAt = now)
        assertNull(MailImportanceScorer.score(item, now))
    }
}
