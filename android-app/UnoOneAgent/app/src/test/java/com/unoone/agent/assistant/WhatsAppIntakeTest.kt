package com.unoone.agent.assistant

import com.unoone.agent.storage.entity.NotificationEventEntity
import org.junit.Assert.*
import org.junit.Test

/** Pure JVM battery for the read-only WhatsApp intake derivation. */
class WhatsAppIntakeTest {

    private fun event(
        id: Long = 1,
        packageName: String = "com.whatsapp",
        title: String = "Amma",
        text: String = "hi beta",
        postedAt: Long = 42,
    ) = NotificationEventEntity(id = id, packageName = packageName, title = title, text = text, postedAt = postedAt, receivedAt = postedAt + 1)

    @Test fun `whatsapp event becomes whatsapp-channel message keyed by source event`() {
        val row = WhatsAppIntake.parse(event(id = 9), seenAt = 77L)!!
        assertEquals("whatsapp-9", row.id)
        assertEquals(WhatsAppIntake.CHANNEL, row.channel)
        assertEquals("Amma", row.sender)
        assertEquals("hi beta", row.text)
        assertEquals(42L, row.postedAt) // posting time is the notification's time, not sight time
        assertEquals(77L, row.seenAt)
        assertEquals(9L, row.sourceEventId)
    }

    @Test fun `dual whatsapp apps are accepted and others are refused`() {
        assertNotNull(WhatsAppIntake.parse(event(packageName = "com.whatsapp.w4b"), 1L))
        assertNull(WhatsAppIntake.parse(event(packageName = "com.android.systemui"), 1L))
        assertNull(WhatsAppIntake.parse(event(packageName = "com.whatsapp.fakew"), 1L))
    }

    @Test fun `empty content derives nothing - no invention`() {
        assertNull(WhatsAppIntake.parse(event(title = "  ", text = "  "), 1L))
    }

    @Test fun `sender and text are hard-clipped`() {
        val row = WhatsAppIntake.parse(
            event(title = "S".repeat(500), text = "T".repeat(2000)), 1L)!!
        assertEquals("S".repeat(WhatsAppIntake.MAX_SENDER), row.sender)
        assertEquals("T".repeat(WhatsAppIntake.MAX_TEXT), row.text)
    }

    @Test fun `title-only events still derive a row`() {
        val row = WhatsAppIntake.parse(event(title = "Group X", text = ""), 1L)!!
        assertEquals("Group X", row.sender)
        assertEquals("", row.text)
    }
}