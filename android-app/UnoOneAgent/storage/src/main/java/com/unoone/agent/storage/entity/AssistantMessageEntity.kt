package com.unoone.agent.storage.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One assistant-visible inbound message derived from the read-only notification intake —
 * currently the WhatsApp channel (com.whatsapp / com.whatsapp.w4b), mirroring the desktop
 * watcher's discipline: INBOUND data collection only. Nothing here can reply or act; sending
 * stays the user-review draft lane in PhoneControl.
 *
 * Rows are idempotent by [sourceEventId] — a re-run of the sweep over the same notification
 * events inserts nothing. Like scheduled_tasks/notification_events this generation, there is
 * no vault mirror: a wiped database ends the store; it re-arms from live notifications.
 */
@Entity(
    tableName = "assistant_messages",
    indices = [Index("postedAt"), Index("channel"), Index(value = ["sourceEventId"], unique = true)]
)
data class AssistantMessageEntity(
    @PrimaryKey val id: String,
    /** Channel identity, e.g. "whatsapp". Extensible without a migration. */
    val channel: String,
    /** Contact/group name as presented by the notification title (bounded at capture). */
    val sender: String,
    /** Message snippet as presented by the notification text (bounded at capture). */
    val text: String,
    val postedAt: Long,
    val seenAt: Long,
    /** notification_events.id this row was derived from; unique across the table. */
    val sourceEventId: Long,
)