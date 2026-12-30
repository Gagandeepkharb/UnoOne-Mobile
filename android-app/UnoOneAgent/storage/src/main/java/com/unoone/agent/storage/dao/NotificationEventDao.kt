package com.unoone.agent.storage.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.unoone.agent.storage.entity.NotificationEventEntity
import kotlinx.coroutines.flow.Flow

/** Read-only notification intake store (user-granted listener access; no act/reply rights). */
@Dao
interface NotificationEventDao {
    @Insert
    suspend fun insert(event: NotificationEventEntity): Long

    @Query("SELECT * FROM notification_events ORDER BY postedAt DESC LIMIT :n")
    fun observeRecent(n: Int): Flow<List<NotificationEventEntity>>

    @Query("SELECT * FROM notification_events ORDER BY postedAt DESC LIMIT :n")
    suspend fun recent(n: Int): List<NotificationEventEntity>

    /** Retention bound: intake is context, not an archive — keeps the newest :keep rows. */
    @Query("DELETE FROM notification_events WHERE id NOT IN " +
        "(SELECT id FROM notification_events ORDER BY postedAt DESC, id DESC LIMIT :keep)")
    suspend fun retainNewest(keep: Int): Int

    @Query("SELECT COUNT(*) FROM notification_events")
    suspend fun count(): Int

    /** Assistant sweep intake: events newer than the committed cursor, oldest first. */
    @Query("SELECT * FROM notification_events WHERE id > :cursorId AND packageName IN (:packages) " +
        "ORDER BY id ASC LIMIT :n")
    suspend fun afterId(cursorId: Long, packages: List<String>, n: Int): List<NotificationEventEntity>

    @Query("SELECT MAX(id) FROM notification_events")
    suspend fun maxId(): Long?

    @Query("DELETE FROM notification_events")
    suspend fun deleteAll(): Int
}