package com.unoone.agent.assistant

import com.unoone.agent.storage.entity.AssistantMessageEntity
import com.unoone.agent.storage.entity.NotificationEventEntity

/**
 * Google-intake derivation (2026-11-15 owner cure: "popups only WhatsApp, nothing from
 * calendar and Gmail") — turns read-only notification-listener capture of Gmail and
 * Calendar arrivals into assistant-visible digest lines, next to the WhatsApp lane.
 * Mirrors the WhatsAppIntake discipline exactly: inbound data only, bounded clips, no
 * send path, no content invention (the notification is the sole source of truth — no
 * notification means no message row). Pure (no Android deps) so the JVM battery tests
 * the extraction rules exactly as they ship.
 */
object GoogleIntake {
    const val GMAIL = "gmail"
    const val CALENDAR = "calendar"
    val GMAIL_PACKAGES = listOf("com.google.android.gm")
    val CALENDAR_PACKAGES = listOf("com.google.android.calendar")
    val PACKAGES = GMAIL_PACKAGES + CALENDAR_PACKAGES

    const val MAX_SENDER = 120
    const val MAX_TEXT = 800

    /**
     * One message per notification event; null when the event is neither Gmail nor
     * Calendar or carries no usable content. The sender keeps the notification title
     * (Gmail subjects / calendar event names — honest presentation, never parsed apart),
     * with the app label as fallback so a blank title still says where the line came from.
     */
    fun parse(event: NotificationEventEntity, seenAt: Long): AssistantMessageEntity? {
        val channel = when (event.packageName) {
            in GMAIL_PACKAGES -> GMAIL
            in CALENDAR_PACKAGES -> CALENDAR
            else -> return null
        }
        val title = event.title.trim()
        val text = event.text.trim()
        if (title.isBlank() && text.isBlank()) return null
        return AssistantMessageEntity(
            id = "$channel-${event.id}",
            channel = channel,
            sender = title.ifBlank { if (channel == GMAIL) "Gmail" else "Calendar" }.take(MAX_SENDER),
            text = text.take(MAX_TEXT),
            postedAt = event.postedAt,
            seenAt = seenAt,
            sourceEventId = event.id,
        )
    }
}
