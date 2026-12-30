package com.unoone.agent.storage.entity

import androidx.room.ForeignKey
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** Inert local correlation only. No prompts, addresses, source text, grants or credentials. */
@Entity(tableName = "conversation_workflows", indices = [Index("threadId")])
data class ConversationWorkflowEntity(
    @PrimaryKey val id: String, val threadId: String, val kind: String,
    val revision: Long, val checkpoint: String, val taskId: String,
    val sourceDigest: String, val updatedAt: Long
)

@Entity(tableName = "workflow_step_links", primaryKeys = ["workflowId", "stepId"], foreignKeys = [ForeignKey(entity=ConversationWorkflowEntity::class, parentColumns=["id"], childColumns=["workflowId"], onDelete=ForeignKey.NO_ACTION, onUpdate=ForeignKey.NO_ACTION)])
data class WorkflowStepLinkEntity(
    val workflowId: String, val stepId: String, val kind: String,
    val receiptId: String, val status: String, val reviewDigest: String, val observedAt: Long
)
