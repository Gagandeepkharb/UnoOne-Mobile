package com.unoone.agent.storage.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.unoone.agent.storage.entity.ScheduledTaskEntity
import kotlinx.coroutines.flow.Flow

/** Scheduled task store: user-authored commands the agent runs in the background. */
@Dao
interface AgentTaskDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(task: ScheduledTaskEntity)

    @Query("SELECT * FROM scheduled_tasks ORDER BY nextRunAt ASC")
    fun observeAll(): Flow<List<ScheduledTaskEntity>>

    /** Due tasks only; a disabled or already-re-armed task never runs twice in one cycle. */
    @Query("SELECT * FROM scheduled_tasks WHERE enabled = 1 AND (lastRunStatus IS NULL OR lastRunStatus NOT IN ('IN_FLIGHT', 'INTERRUPTED')) AND nextRunAt <= :now ORDER BY nextRunAt ASC LIMIT :limit")
    suspend fun dueTasks(now: Long, limit: Int): List<ScheduledTaskEntity>

    /** The earliest live run time; null when nothing is armed. */
    // A repeating task counts even while marked in flight: its next time was set when the attempt
    // began. Leaving it out meant one killed run left nothing planned at all.
    @Query("SELECT MIN(nextRunAt) FROM scheduled_tasks WHERE enabled = 1 AND (intervalMillis > 0 OR lastRunStatus IS NULL OR lastRunStatus NOT IN ('IN_FLIGHT', 'INTERRUPTED'))")
    suspend fun nextEnabledTime(): Long?

    /** Marks the attempt BEFORE executing so a killed run is never silently invisible. */
    @Query("UPDATE scheduled_tasks SET lastRunAt = :at, lastRunStatus = 'IN_FLIGHT', " +
        // A repeating task keeps its clock time: the next run is counted from when it was DUE, not
        // from when the phone got round to it, so "8 am every day" does not creep later each day.
        "nextRunAt = CASE WHEN intervalMillis > 0 THEN nextRunAt + intervalMillis * ((:at - nextRunAt) / intervalMillis + 1) ELSE nextRunAt END " +
        "WHERE id = :id AND enabled = 1 AND nextRunAt <= :at AND (lastRunStatus IS NULL OR lastRunStatus NOT IN ('IN_FLIGHT', 'INTERRUPTED'))")
    suspend fun markAttempt(id: String, at: Long): Int

    /** Completion records the receipt; a one-shot ends (enabled=0), interval keeps its already re-armed time. */
    @Query("UPDATE scheduled_tasks SET lastRunStatus = :status, lastReceipt = :receipt, " +
        "enabled = CASE WHEN intervalMillis > 0 THEN enabled ELSE 0 END WHERE id = :id")
    suspend fun markCompleted(id: String, status: String, receipt: String)

    /** Only the owner of this exact attempt may finish it; a late callback cannot overwrite a newer claim. */
    @Query("UPDATE scheduled_tasks SET lastRunStatus = :status, lastReceipt = :receipt, " +
        "enabled = CASE WHEN intervalMillis > 0 THEN enabled ELSE 0 END " +
        "WHERE id = :id AND lastRunStatus = 'IN_FLIGHT' AND lastRunAt = :at")
    suspend fun completeClaim(id: String, at: Long, status: String, receipt: String): Int

    @Query("UPDATE scheduled_tasks SET enabled = 0 WHERE id = :id")
    suspend fun disable(id: String): Int

    @Query("UPDATE scheduled_tasks SET enabled = 1, nextRunAt = :nextRunAt, lastRunStatus = NULL WHERE id = :id AND (lastRunStatus IS NULL OR lastRunStatus != 'IN_FLIGHT')")
    suspend fun enable(id: String, nextRunAt: Long): Int

    @Query("DELETE FROM scheduled_tasks WHERE id = :id")
    suspend fun delete(id: String): Int

    @Query("SELECT * FROM scheduled_tasks ORDER BY nextRunAt ASC")
    suspend fun all(): List<ScheduledTaskEntity>

    @Query("SELECT * FROM scheduled_tasks WHERE id = :id")
    suspend fun get(id: String): ScheduledTaskEntity?

    /**
     * Runs killed mid-execution (process death, WorkManager stop) leave IN_FLIGHT rows with no
     * receipt. They are never overwritten or re-run silently: the sweep marks them INTERRUPTED
     * with an honest receipt, and a killed task is disabled — a fresh run requires the
     * user's explicit re-enable in the Scheduled tasks screen, never an invisible rerun.
     */
    @Query("UPDATE scheduled_tasks SET lastRunStatus = 'INTERRUPTED', " +
        "lastReceipt = 'Run was interrupted before completing; it was not re-run. Re-enable it in Scheduled tasks if you want a fresh run.' " +
        "WHERE lastRunStatus = 'IN_FLIGHT' AND lastRunAt IS NOT NULL AND lastRunAt < :cutoff")
    suspend fun sweepInterrupted(cutoff: Long): Int

    @Query("UPDATE scheduled_tasks SET enabled = 0 WHERE lastRunStatus = 'INTERRUPTED' AND intervalMillis = 0")
    suspend fun disableInterruptedOneShots(): Int

    /**
     * A repeating task whose run was cut short is not run again for that slot, and it is not
     * switched off for good either: its next time was already set when the attempt began, so it
     * simply waits for it. The receipt says what happened.
     */
    @Query("UPDATE scheduled_tasks SET lastRunStatus = 'FAILED', " +
        "lastReceipt = 'The last run was cut short before it finished. It was not repeated; it runs again at its next time.' " +
        "WHERE lastRunStatus = 'INTERRUPTED' AND intervalMillis > 0 AND enabled = 1")
    suspend fun resumeInterruptedRepeating(): Int

    @Query("SELECT COUNT(*) FROM scheduled_tasks WHERE lastRunStatus = 'IN_FLIGHT'")
    suspend fun inFlight(): Int
}