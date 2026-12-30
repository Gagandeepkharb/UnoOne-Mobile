package com.unoone.agent.storage.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.unoone.agent.storage.entity.LocalReminderEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface LocalReminderDao {
    @Insert suspend fun insert(row: LocalReminderEntity)
    @Query("SELECT * FROM local_reminders ORDER BY dueAt, id LIMIT 500")
    fun observe(): Flow<List<LocalReminderEntity>>
    @Query("SELECT * FROM local_reminders ORDER BY dueAt, id LIMIT 500")
    suspend fun snapshot(): List<LocalReminderEntity>
    @Query("SELECT COUNT(*) FROM local_reminders") suspend fun count(): Int
    @Query("SELECT * FROM local_reminders WHERE id = :id") suspend fun get(id: String): LocalReminderEntity?
    @Query("SELECT * FROM local_reminders WHERE state = 'READY' AND dueAt <= :now ORDER BY dueAt, id LIMIT :limit")
    suspend fun due(now: Long, limit: Int): List<LocalReminderEntity>
    @Query("SELECT * FROM local_reminders WHERE state = 'READY' ORDER BY dueAt, id LIMIT 1")
    suspend fun earliest(): LocalReminderEntity?

    @Query("UPDATE local_reminders SET state = 'CLAIMED', claimedAt = :now, updatedAt = :now, outcome = 'Delivery reserved; outcome not yet known' WHERE id = :id AND revision = :revision AND state = 'READY' AND dueAt <= :now")
    suspend fun claim(id: String, revision: Long, now: Long): Int

    /** No stale worker can overwrite a newer user decision. */
    @Query("UPDATE local_reminders SET state = :state, dueAt = :dueAt, revision = revision + 1, updatedAt = :now, notifiedAt = :notifiedAt, outcome = :outcome, claimedAt = NULL WHERE id = :id AND revision = :revision AND state = 'CLAIMED'")
    suspend fun finishClaim(id: String, revision: Long, state: String, dueAt: Long, now: Long, notifiedAt: Long?, outcome: String): Int

    @Query("UPDATE local_reminders SET title = :title, dueAt = :dueAt, zoneId = :zone, anchorDate = :date, localTime = :time, recurrence = :recurrence, state = 'READY', revision = revision + 1, updatedAt = :now, claimedAt = NULL, outcome = 'Schedule explicitly saved by user' WHERE id = :id AND revision = :revision")
    suspend fun edit(id: String, revision: Long, title: String, dueAt: Long, zone: String, date: String, time: String, recurrence: String, now: Long): Int

    @Query("UPDATE local_reminders SET state = :state, dueAt = :dueAt, revision = revision + 1, updatedAt = :now, completedAt = :completedAt, claimedAt = NULL, outcome = :outcome WHERE id = :id AND revision = :revision")
    suspend fun decide(id: String, revision: Long, state: String, dueAt: Long, now: Long, completedAt: Long?, outcome: String): Int

    @Query("UPDATE local_reminders SET title = :title, revision = revision + 1, updatedAt = :now WHERE id = :id AND revision = :revision")
    suspend fun rename(id: String, revision: Long, title: String, now: Long): Int

    /** Finished reminders older than [before]; open ones are never touched. */
    @Query("DELETE FROM local_reminders WHERE state IN ('DONE','CANCELLED') AND updatedAt < :before")
    suspend fun purgeFinished(before: Long): Int

    @Query("DELETE FROM local_reminders WHERE id = :id AND revision = :revision")
    suspend fun delete(id: String, revision: Long): Int

    /** Never replay uncertain attempts, including across process death/reboot. */
    @Query("UPDATE local_reminders SET state = 'UNKNOWN', revision = revision + 1, updatedAt = :now, outcome = 'Interrupted delivery: may or may not have posted. Review and explicitly snooze/edit to retry.' WHERE state = 'CLAIMED' AND claimedAt < :before")
    suspend fun markInterrupted(before: Long, now: Long): Int

    @Query("UPDATE local_reminders SET state = 'READY', revision = revision + 1, updatedAt = :now, outcome = 'User explicitly resumed notification delivery' WHERE state = 'BLOCKED'")
    suspend fun resumeBlocked(now: Long): Int
}
