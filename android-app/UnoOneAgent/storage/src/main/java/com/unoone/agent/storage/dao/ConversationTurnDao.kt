package com.unoone.agent.storage.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.unoone.agent.storage.entity.ConversationThreadEntity
import com.unoone.agent.storage.entity.ConversationTurnEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface ConversationTurnDao {
    @Insert
    suspend fun insert(turn: ConversationTurnEntity): Long

    @Update
    suspend fun update(turn: ConversationTurnEntity)

    /** Newest turns across all sessions, for the conversation-history UI. */
    @Query("SELECT * FROM conversation_turns ORDER BY createdAt DESC")
    fun getAll(): Flow<List<ConversationTurnEntity>>

    /** One session's turns in spoken order. */
    @Query("SELECT * FROM conversation_turns WHERE sessionId = :sessionId ORDER BY createdAt ASC, id ASC")
    suspend fun getSession(sessionId: String): List<ConversationTurnEntity>

    /** One thread's turns in spoken order — the chat screen's source. */
    // Limit newest first. Applying LIMIT to ascending history freezes a long conversation.
    @Query("""SELECT * FROM (
        SELECT * FROM conversation_turns WHERE threadId = :threadId
        ORDER BY createdAt DESC, id DESC LIMIT 200
    ) ORDER BY createdAt ASC, id ASC""")
    fun observeThreadTurns(threadId: String): Flow<List<ConversationTurnEntity>>

    /** The most recent turns of a thread, for planning-context recall (newest first). */
    @Query("SELECT * FROM conversation_turns WHERE threadId = :threadId ORDER BY createdAt DESC, id DESC LIMIT :n")
    suspend fun recentTurns(threadId: String, n: Int): List<ConversationTurnEntity>

    @Query("SELECT * FROM conversation_turns WHERE id = :id")
    suspend fun getById(id: Long): ConversationTurnEntity?

    /** Every turn, one-shot — used by vault hydration to dedupe known records. */
    @Query("SELECT * FROM conversation_turns")
    suspend fun allOnce(): List<ConversationTurnEntity>

    /** Turns not yet mirrored to the vault (created while detached/locked). */
    @Query("SELECT * FROM conversation_turns WHERE (vaultRecordId IS NULL OR id IN (SELECT localId FROM pending_writes WHERE recordKind IN ('TRANSCRIPT'))) ORDER BY id ASC")
    suspend fun notSynced(): List<ConversationTurnEntity>

    /** Link a cache row to the vault record it was mirrored as. */
    @Query("UPDATE conversation_turns SET vaultRecordId = :vaultRecordId, vaultRevision = :vaultRevision WHERE id = :id")
    suspend fun setVaultLink(id: Long, vaultRecordId: String, vaultRevision: Int): Int

    /** Cache eviction that can never lose data: only already-synced turns. */
    @Query("DELETE FROM conversation_turns WHERE createdAt < :cutoff AND vaultRecordId IS NOT NULL AND id NOT IN (SELECT localId FROM pending_writes WHERE recordKind IN ('TRANSCRIPT'))")
    suspend fun deleteOlderThanSynced(cutoff: Long): Int

    /** Vault-disconnect cleanup that can never lose data: only synced turns. */
    @Query("DELETE FROM conversation_turns WHERE vaultRecordId IS NOT NULL AND id NOT IN (SELECT localId FROM pending_writes WHERE recordKind IN ('TRANSCRIPT'))")
    suspend fun deleteSynced(): Int

    /**
     * The cached turn linked to one vault record — used by vault hydration to
     * propagate a tombstone authored on another host.
     */
    @Query("SELECT * FROM conversation_turns WHERE vaultRecordId = :vaultRecordId LIMIT 1")
    suspend fun getByVaultRecordId(vaultRecordId: String): ConversationTurnEntity?

    /** Deletes one cached turn (vault-tombstone propagation). */
    @Query("DELETE FROM conversation_turns WHERE id = :id")
    suspend fun deleteById(id: Long): Int

    /** Deletes every cached turn. Returns rows deleted. */
    @Query("DELETE FROM conversation_turns")
    suspend fun deleteAll(): Int

    // --- Conversation threads (chat UI history drawer). ----------------------

    /**
     * Creates the thread only if missing ([title] wins on create, e.g. the
     * vault hydration path titling from the first turn); an existing thread's
     * title is never rewritten by this path.
     */
    @Query(
        "INSERT OR IGNORE INTO conversation_threads (id, title, createdAt, lastActiveAt, archived) " +
            "VALUES (:id, :title, :now, :now, 0)",
    )
    suspend fun ensureThread(id: String, title: String, now: Long)

    /** Bumps the drawer ordering / "last activity" of an existing thread. */
    @Query("UPDATE conversation_threads SET lastActiveAt = :lastActiveAt WHERE id = :id")
    suspend fun touchThread(id: String, lastActiveAt: Long): Int

    /** One-shot read for the orchestrator's title check and the drawer tests. */
    @Query("SELECT * FROM conversation_threads WHERE id = :id")
    suspend fun getThread(id: String): ConversationThreadEntity?

    /** Recent display plus ALL unresolved owners (including archived). Recovery never inherits the recent-50 cutoff. */
    @Query("SELECT * FROM conversation_threads WHERE id IN (SELECT threadId FROM conversation_workflows WHERE checkpoint IN ('RESERVED','NEEDS_RECONCILIATION') OR EXISTS (SELECT 1 FROM workflow_step_links l WHERE l.workflowId=conversation_workflows.id AND l.status='NEEDS_RECONCILIATION') LIMIT 1001) OR id IN (SELECT id FROM conversation_threads WHERE archived=0 ORDER BY lastActiveAt DESC LIMIT 50) ORDER BY lastActiveAt DESC")
    fun observeThreads(): Flow<List<ConversationThreadEntity>>

    /** Drawer-level hide only: no turns are deleted, so no unsynced data is lost. */
    @Query("UPDATE conversation_threads SET archived = 1 WHERE id = :id")
    suspend fun archiveThread(id: String): Int

    /**
     * Session-start adoption (Power-style universal memory): the single most recently
     * active live thread. When no lane has chosen a thread, the orchestrator resumes
     * this one, so conversation memory persists across restarts in every entry lane
     * and for every loaded model. Archived threads are never resumed.
     */
    @Query("SELECT id FROM conversation_threads WHERE archived = 0 ORDER BY lastActiveAt DESC, createdAt DESC LIMIT 1")
    suspend fun mostRecentNonArchivedThreadId(): String?
}