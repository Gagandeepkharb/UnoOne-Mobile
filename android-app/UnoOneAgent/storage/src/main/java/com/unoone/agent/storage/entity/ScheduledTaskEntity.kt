package com.unoone.agent.storage.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One user-authored scheduled task: the instruction is the user's own verbatim command text,
 * never model-authored, and runs through the same verified orchestrator and safety gates as an
 * interactive command — in the background where the screen is not available, anything that
 * needs the screen fails honestly into the run receipt instead of guessing.
 *
 * Receipts ([lastRunStatus]/[lastReceipt]) record what the run ACTUALLY produced — never an
 * assumption of success. Tasks are device-local only: no vault mirror this generation, so a
 * wipe of the encrypted database ends the schedule; nothing is ever silently re-armed.
 */
@Entity(tableName = "scheduled_tasks", indices = [Index("nextRunAt")])
data class ScheduledTaskEntity(
    @PrimaryKey val id: String,
    /** Short user-facing label; the create form defaults it to the instruction's first line. */
    val title: String,
    /** The exact user command text; executed verbatim, never edited by the model. */
    val instruction: String,
    val nextRunAt: Long,
    /** 0 = one-shot. Interval tasks re-arm from the moment the attempt starts. */
    val intervalMillis: Long = 0,
    val enabled: Boolean = true,
    val createdAt: Long,
    val lastRunAt: Long? = null,
    /** One of IN_FLIGHT, VERIFIED, ACTION_VERIFIED, RESPONDED, UNVERIFIED, NEEDS_USER, FAILED, CANCELLED, INTERRUPTED. */
    val lastRunStatus: String? = null,
    val lastReceipt: String? = null,
)