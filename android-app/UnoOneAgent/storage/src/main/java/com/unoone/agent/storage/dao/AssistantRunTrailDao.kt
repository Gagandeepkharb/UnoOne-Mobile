package com.unoone.agent.storage.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.unoone.agent.storage.entity.AssistantRunTrailEntity

/** The agent's remembered-activities store: one honest receipt row per run, bounded retention. */
@Dao
interface AssistantRunTrailDao {
    @Insert
    suspend fun insert(trail: AssistantRunTrailEntity)

    @Query("SELECT * FROM assistant_run_trails ORDER BY startedAt DESC LIMIT :n")
    suspend fun recent(n: Int): List<AssistantRunTrailEntity>

    /** Retention bound: keeps the newest :keep rows, deletes the rest. */
    @Query("DELETE FROM assistant_run_trails WHERE id NOT IN " +
        "(SELECT id FROM assistant_run_trails ORDER BY startedAt DESC, id DESC LIMIT :keep)")
    suspend fun retainNewest(keep: Int): Int

    @Query("SELECT COUNT(*) FROM assistant_run_trails")
    suspend fun count(): Int

    @Query("DELETE FROM assistant_run_trails")
    suspend fun deleteAll(): Int
}