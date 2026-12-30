package com.unoone.agent.storage.dao

import androidx.room.*
import com.unoone.agent.storage.entity.CalendarOperationEntity

@Dao interface CalendarOperationDao {
    @Query("UPDATE calendar_operations SET expectedJson=:json, state=:state WHERE operationId=:id AND state='UNCERTAIN'")
    suspend fun probeEvidence(id: String, json: String, state: String): Int
    @Query("SELECT c.* FROM calendar_operations c WHERE EXISTS (SELECT 1 FROM workflow_step_links l WHERE l.receiptId=c.operationId AND l.workflowId=c.workflowId AND l.kind='NATIVE_CALENDAR_PROBE') ORDER BY c.rowid DESC LIMIT 1")
    suspend fun probeReceipts(): List<CalendarOperationEntity>
    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun reserve(row: CalendarOperationEntity)
    @Query("SELECT * FROM calendar_operations WHERE workflowId=:workflowId AND threadId=:threadId")
    suspend fun forWorkflow(workflowId: String, threadId: String): CalendarOperationEntity?
    @Query("UPDATE calendar_operations SET eventUri=:uri WHERE operationId=:id AND state='UNCERTAIN' AND eventUri IS NULL")
    suspend fun rememberUri(id: String, uri: String): Int
    @Query("UPDATE calendar_operations SET state='VERIFIED_SAVED_LOCALLY' WHERE operationId=:id AND eventUri=:uri AND state='UNCERTAIN'")
    suspend fun verified(id: String, uri: String): Int
}
