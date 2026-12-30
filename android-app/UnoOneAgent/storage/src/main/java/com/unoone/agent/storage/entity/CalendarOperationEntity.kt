package com.unoone.agent.storage.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** Inert encrypted local evidence, never a queue or restored approval; excluded from vault sync. */
@Entity(tableName = "calendar_operations", indices = [Index(value = ["workflowId"], unique = true)])
data class CalendarOperationEntity(
    @PrimaryKey val operationId: String,
    val workflowId: String,
    val threadId: String,
    val reviewDigest: String,
    val state: String,
    val eventUri: String?,
    val expectedJson: String,
    val createdAt: Long,
)
