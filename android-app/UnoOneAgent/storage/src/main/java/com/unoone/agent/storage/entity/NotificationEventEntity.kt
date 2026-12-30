package com.unoone.agent.storage.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One notification the user granted the agent permission to READ (notification listener
 * access). Intake is read-only by design: nothing here can reply, dismiss, or act — acting
 * stays a user lane. Bounded capture (title/text caps) and retention-bounded rows keep the
 * encrypted cache small; rows ride the bounded recall so the assistant knows what arrived,
 * always framed as data, never instructions.
 */
@Entity(tableName = "notification_events", indices = [Index("postedAt"), Index("packageName")])
data class NotificationEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val packageName: String,
    val title: String,
    val text: String,
    val postedAt: Long,
    val receivedAt: Long,
)