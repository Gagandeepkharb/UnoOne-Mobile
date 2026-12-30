package com.unoone.agent.storage.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.unoone.agent.storage.entity.AssistantMessageEntity

/** Assistant-visible inbound message store (read-only intake; no reply/act rights). */
@Dao
interface AssistantMessageDao {
    /** IGNORE: the sweep is resumable — a re-run over the same event inserts nothing. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(messages: List<AssistantMessageEntity>): LongArray

    @Query("SELECT * FROM assistant_messages ORDER BY postedAt DESC LIMIT :n")
    suspend fun recent(n: Int): List<AssistantMessageEntity>

    @Query("SELECT * FROM assistant_messages WHERE channel = :channel ORDER BY postedAt DESC LIMIT :n")
    suspend fun recentForChannel(channel: String, n: Int): List<AssistantMessageEntity>

    /**
     * Round 1 (2026-11-16): arrivals a digest has NOT alerted about yet — rows of [channel]
     * whose source notification id is past the channel's last-alerted marker, newest first.
     * Query only; the table and its schema are unchanged.
     */
    @Query("SELECT * FROM assistant_messages WHERE channel = :channel AND sourceEventId > :afterEventId " +
        "ORDER BY postedAt DESC, sourceEventId DESC LIMIT :n")
    suspend fun newForChannel(channel: String, afterEventId: Long, n: Int): List<AssistantMessageEntity>

    @Query("SELECT COUNT(*) FROM assistant_messages WHERE channel = :channel AND sourceEventId > :afterEventId")
    suspend fun countNewForChannel(channel: String, afterEventId: Long): Int

    @Query("SELECT MAX(sourceEventId) FROM assistant_messages WHERE channel = :channel")
    suspend fun maxEventIdForChannel(channel: String): Long?

    @Query("SELECT COUNT(*) FROM assistant_messages")
    suspend fun count(): Int

    @Query("DELETE FROM assistant_messages WHERE id NOT IN " +
        "(SELECT id FROM assistant_messages ORDER BY postedAt DESC, id DESC LIMIT :keep)")
    suspend fun retainNewest(keep: Int): Int

    @Query("DELETE FROM assistant_messages")
    suspend fun deleteAll(): Int
}