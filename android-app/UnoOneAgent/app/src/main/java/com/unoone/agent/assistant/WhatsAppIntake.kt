package com.unoone.agent.assistant

import com.unoone.agent.storage.entity.AssistantMessageEntity
import com.unoone.agent.storage.entity.NotificationEventEntity

/**
 * Pure WhatsApp-intake derivation: turns read-only notification-listener capture into
 * assistant-visible inbound messages. Mirrors the desktop watcher's discipline — inbound
 * data only, bounded clips, no send path and no content invention; the notification is the
 * sole source of truth, so no notification means no message row. Pure (no Android deps)
 * so the JVM battery tests the extraction rules exactly as they ship.
 */
object WhatsAppIntake {
    const val CHANNEL = "whatsapp"
    val PACKAGES = listOf("com.whatsapp", "com.whatsapp.w4b")

    const val MAX_SENDER = 120
    const val MAX_TEXT = 800

    /**
     * One message per notification event; null when the event is not WhatsApp or carries
     * no usable content. Group titles keep their full presentation (never parsed apart —
     * honest, even if noisier), sender/text clipped hard.
     */
    fun parse(event: NotificationEventEntity, seenAt: Long): AssistantMessageEntity? {
        if (event.packageName !in PACKAGES) return null
        val sender = event.title.trim()
        val text = event.text.trim()
        if (sender.isBlank() && text.isBlank()) return null
        return AssistantMessageEntity(
            id = "$CHANNEL-${event.id}",
            channel = CHANNEL,
            sender = sender.take(MAX_SENDER),
            text = text.take(MAX_TEXT),
            postedAt = event.postedAt,
            seenAt = seenAt,
            sourceEventId = event.id,
        )
    }
}