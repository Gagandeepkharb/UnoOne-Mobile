package com.unoone.agent.storage.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** Local-only encrypted Room data. A title is display text, NEVER an executable command.
 * CLAIMED is deliberately not retryable: a crash at the OS notification boundary is uncertain.
 * revision fences edits/cancel/snooze against already-enqueued workers. No vault mirroring.
 */
@Entity(tableName = "local_reminders", indices = [Index(value = ["state", "dueAt"])])
data class LocalReminderEntity(
    @PrimaryKey val id: String,
    val title: String,
    val dueAt: Long,
    val zoneId: String,
    val anchorDate: String,
    val localTime: String,
    val recurrence: String, // NONE, DAILY, WEEKLY (anchor weekday)
    val state: String = "READY", // READY, CLAIMED, BLOCKED, UNKNOWN, NOTIFIED, DONE, CANCELLED
    val revision: Long = 1,
    val createdAt: Long,
    val updatedAt: Long,
    val claimedAt: Long? = null,
    val notifiedAt: Long? = null, // notify() returned; not proof user saw it
    val completedAt: Long? = null, // ONLY an explicit user Done action
    val outcome: String = "Not yet posted",
)
