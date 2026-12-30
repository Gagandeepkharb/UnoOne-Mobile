package com.unoone.agent.storage.dao

import androidx.room.*
import com.unoone.agent.storage.entity.ConversationWorkflowEntity
import com.unoone.agent.storage.entity.WorkflowStepLinkEntity

@Dao interface ConversationWorkflowDao {
    @Query("SELECT * FROM conversation_workflows WHERE threadId = :threadId ORDER BY updatedAt DESC LIMIT 20")
    suspend fun forThread(threadId: String): List<ConversationWorkflowEntity>
    @Query("SELECT COUNT(*) FROM conversation_workflows WHERE checkpoint IN ('RESERVED','NEEDS_RECONCILIATION') OR EXISTS (SELECT 1 FROM workflow_step_links l WHERE l.workflowId=conversation_workflows.id AND l.status='NEEDS_RECONCILIATION')")
    suspend fun unresolvedCount(): Int
    @Query("SELECT COUNT(*) FROM conversation_workflows WHERE kind NOT IN ('MAIL_REPLY','LOCAL_CALENDAR_WRITE','LOCAL_CALENDAR','LOCAL_REMINDER','LOCAL_NOTE') OR checkpoint NOT IN ('NEEDS_SELECTION','NEEDS_CONNECTION','NEEDS_PERMISSION','NEEDS_CLARIFICATION','CONTINUE_REQUIRED','READING','READY_FOR_LOCAL_DRAFT','GENERATING','DRAFT_AVAILABLE','EXACT_REVIEW','RESERVED','VERIFIED','SAVED_LOCALLY','NEEDS_RECONCILIATION','STOPPED','UNAVAILABLE')")
    suspend fun unknownWorkflows(): Int
    @Query("SELECT COUNT(*) FROM workflow_step_links WHERE status NOT IN ('NEEDS_RECONCILIATION','VERIFIED','SAVED_LOCALLY','VERIFIED_SAVED_LOCALLY','REJECTED','REJECTED_NO_DISPATCH','PROBE_QUALIFIED') OR kind NOT IN ('PROVIDER','NOTE','LOCAL_REMINDER','NATIVE_CALENDAR','NATIVE_CALENDAR_PROBE')")
    suspend fun unknownLinks(): Int
    @Query("SELECT COUNT(*) FROM conversation_workflows w WHERE NOT EXISTS (SELECT 1 FROM conversation_threads t WHERE t.id=w.threadId)")
    suspend fun orphanOwners(): Int
    @Query("SELECT threadId FROM conversation_workflows WHERE id=:id")
    suspend fun owner(id: String): String?
    @Query("SELECT * FROM conversation_workflows WHERE threadId=:threadId AND (checkpoint IN ('RESERVED','NEEDS_RECONCILIATION') OR EXISTS (SELECT 1 FROM workflow_step_links l WHERE l.workflowId=conversation_workflows.id AND l.status='NEEDS_RECONCILIATION')) ORDER BY updatedAt ASC LIMIT 1001")
    suspend fun unresolved(threadId: String): List<ConversationWorkflowEntity>
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insert(row: ConversationWorkflowEntity): Long
    @Query("UPDATE conversation_workflows SET revision=:revision, checkpoint=:checkpoint, taskId=:taskId, sourceDigest=:digest, updatedAt=:now WHERE id=:id AND revision <= :revision")
    suspend fun checkpoint(id: String, revision: Long, checkpoint: String, taskId: String, digest: String, now: Long): Int
    @Query("SELECT * FROM workflow_step_links WHERE workflowId=:workflowId")
    suspend fun links(workflowId: String): List<WorkflowStepLinkEntity>
    @Query("SELECT * FROM workflow_step_links WHERE workflowId=:workflowId AND stepId=:stepId")
    suspend fun link(workflowId: String, stepId: String): WorkflowStepLinkEntity?
    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun insertLink(link: WorkflowStepLinkEntity)
    @Query("UPDATE workflow_step_links SET status=:status, observedAt=:now WHERE workflowId=:workflowId AND stepId=:stepId AND receiptId=:receiptId")
    suspend fun recordStatus(workflowId: String, stepId: String, receiptId: String, status: String, now: Long): Int
}
