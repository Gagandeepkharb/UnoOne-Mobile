package com.unoone.agent.storage.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * A conversation thread: the user-facing grouping the chat UI shows in its
 * history drawer. One [conversation_turns row][ConversationTurnEntity]
 * carries the [ConversationTurnEntity.threadId] of the thread it belongs to;
 * [sessionId] (one per command invocation) stays the per-command grouping and
 * is untouched.
 *
 * Threads mirror to the shared drive vault through the turns themselves: each
 * TRANSCRIPT record gains the same threadId inside its own payload, so a
 * thread re-hydrates on any host from its records (desktop Power's thread
 * continuity port). [archived] is the only removal path this round —
 * archiving never deletes turns and never loses unsynced data.
 */
@Entity(
    tableName = "conversation_threads",
    indices = [
        Index("lastActiveAt"),
    ],
)
data class ConversationThreadEntity(
    @PrimaryKey val id: String,
    /** First user turn, truncated — set at creation, never rewritten here. */
    val title: String,
    val createdAt: Long = System.currentTimeMillis(),
    /** Bumped every time a turn is recorded in this thread. */
    val lastActiveAt: Long = System.currentTimeMillis(),
    /** Drawer-level hide: no turns are deleted, nothing is lost. */
    @ColumnInfo(defaultValue = "0")
    val archived: Boolean = false,
)