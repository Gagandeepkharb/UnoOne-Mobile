package com.unoone.agent.assistant

import com.unoone.agent.storage.entity.NotificationEventEntity
import org.junit.Assert.*
import org.junit.Test

/**
 * Pure JVM battery for the Google intake derivation (2026-11-15 owner cure: popups were
 * WhatsApp-only). Same honesty contract as WhatsAppIntakeTest: channel-keyed rows, no
 * invention, hard clips, refusals for everything outside the two packages.
 */
class GoogleIntakeTest {

    private fun event(
        id: Long = 1,
        packageName: String = "com.google.android.gm",
        title: String = "Ravi Mehta",
        text: String = "2 new messages",
        postedAt: Long = 42,
    ) = NotificationEventEntity(id = id, packageName = packageName, title = title, text = text, postedAt = postedAt, receivedAt = postedAt + 1)

    @Test fun `gmail event becomes gmail-channel message keyed by source event`() {
        val row = GoogleIntake.parse(event(id = 7), seenAt = 55L)!!
        assertEquals("gmail-7", row.id)
        assertEquals(GoogleIntake.GMAIL, row.channel)
        assertEquals("Ravi Mehta", row.sender)
        assertEquals("2 new messages", row.text)
        assertEquals(42L, row.postedAt)
        assertEquals(55L, row.seenAt)
        assertEquals(7L, row.sourceEventId)
    }

    @Test fun `calendar event becomes calendar-channel message`() {
        val row = GoogleIntake.parse(event(packageName = "com.google.android.calendar", title = "Team sync", text = "3 PM"), 21L)!!
        assertEquals("calendar-1", row.id)
        assertEquals(GoogleIntake.CALENDAR, row.channel)
        assertEquals("Team sync", row.sender)
        assertEquals("3 PM", row.text)
    }

    @Test fun `non-google packages are refused`() {
        assertNull(GoogleIntake.parse(event(packageName = "com.whatsapp"), 1L))
        assertNull(GoogleIntake.parse(event(packageName = "com.google.android.youtube"), 1L))
    }

    @Test fun `empty content derives nothing - no invention`() {
        assertNull(GoogleIntake.parse(event(title = "  ", text = "  "), 1L))
    }

    @Test fun `blank title falls back to the app label, never a blank sender`() {
        val row = GoogleIntake.parse(event(title = "  ", text = "Meeting moved to 4 PM"), 1L)!!
        assertEquals(if (row.channel == GoogleIntake.GMAIL) "Gmail" else "Calendar", row.sender)
    }

    @Test fun `sender and text are hard-clipped`() {
        val row = GoogleIntake.parse(
            event(title = "S".repeat(500), text = "T".repeat(2000)),
            1L,
        )!!
        assertEquals(GoogleIntake.MAX_SENDER, row.sender.length)
        assertEquals(GoogleIntake.MAX_TEXT, row.text.length)
    }
}

/** Digest policy composition across the three channels (WhatsApp head priority). */
class UnifiedDigestTest {

    @Test fun `whatsapp lines keep head priority over google lines`() {
        val lines = DigestPolicy.unifiedDigest(
            whatsapp = listOf("Amma" to "hi beta"),
            gmail = listOf("Gmail" to "new mail"),
            calendar = listOf("Calendar" to "team sync"),
        )
        assertEquals(listOf("Amma", "Gmail", "Calendar"), lines.map { it.heading })
    }

    @Test fun `bound is the same MAX_LINES cap across all channels`() {
        val filler = List(8) { "wa$it" to "x" }
        val lines = DigestPolicy.unifiedDigest(
            whatsapp = filler,
            gmail = listOf("Gmail" to "mail 1", "Gmail" to "mail 2"),
            calendar = listOf("Calendar" to "event 1"),
        )
        assertEquals(DigestPolicy.MAX_LINES, lines.size)
    }

    // Round 1 (2026-11-16): this test used to PROVE the owner's bug — it asserted that a
    // WhatsApp flood left only WhatsApp lines. The reservation below is the cure.
    @Test fun `a whatsapp flood can no longer crowd gmail and calendar out`() {
        val lines = DigestPolicy.unifiedDigest(
            whatsapp = List(8) { "wa$it" to "x" },
            gmail = listOf("Gmail" to "mail 1", "Gmail" to "mail 2"),
            calendar = listOf("Calendar" to "event 1"),
        )
        assertEquals(listOf("wa0", "wa1", "wa2", "Gmail", "Calendar"), lines.map { it.heading })
    }

    @Test fun `reservation only holds room for channels that actually have arrivals`() {
        val waOnly = DigestPolicy.unifiedDigest(List(8) { "wa$it" to "x" }, emptyList(), emptyList())
        assertEquals(DigestPolicy.MAX_LINES, waOnly.size)
        assertTrue(waOnly.all { it.heading.startsWith("wa") })
        val gmailOnly = DigestPolicy.unifiedDigest(List(8) { "wa$it" to "x" }, listOf("Gmail" to "m"), emptyList())
        assertEquals(listOf("wa0", "wa1", "wa2", "wa3", "Gmail"), gmailOnly.map { it.heading })
    }

    @Test fun `unused whatsapp room flows to google lines in order`() {
        val lines = DigestPolicy.unifiedDigest(
            whatsapp = listOf("Amma" to "hi"),
            gmail = List(6) { "g$it" to "m" },
            calendar = listOf("Calendar" to "sync"),
        )
        assertEquals(listOf("Amma", "g0", "g1", "g2", "Calendar"), lines.map { it.heading })
    }

    @Test fun `overflow line is honest and absent when everything fit`() {
        assertEquals("", DigestPolicy.overflowLine(0))
        assertEquals("+4 more in Notification intake", DigestPolicy.overflowLine(4))
    }

    @Test fun `empty everything yields no lines - no invention`() {
        assertTrue(DigestPolicy.unifiedDigest(emptyList(), emptyList(), emptyList()).isEmpty())
    }

    @Test fun `gmail and calendar alone still populate the digest`() {
        val lines = DigestPolicy.unifiedDigest(
            emptyList(),
            gmail = listOf("Gmail" to "invoice from A"),
            calendar = listOf(),
        )
        assertEquals(1, lines.size)
        assertEquals("Gmail", lines[0].heading)
        assertEquals("invoice from A", lines[0].snippet)
    }
}
