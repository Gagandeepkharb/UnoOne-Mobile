package com.unoone.agent.storage.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One trail entry per background/agent run: what was asked, what the run ACTUALLY produced,
 * and when. This is the mobile "remember all activities" store — the phone-side analogue of
 * the desktop AgentRunTrail memory record. Bounded instruction/receipt caps keep rows small;
 * retention keeps the newest rows only. Device-local this generation (no vault mirror): the
 * encrypted database wiping it is honest data loss, never a silent rewrite.
 */
@Entity(tableName = "assistant_run_trails", indices = [Index("startedAt")])
data class AssistantRunTrailEntity(
    @PrimaryKey val id: String,
    /** What launched the run: "scheduled" (Stage-T task), "chat", "assistant". */
    val kind: String,
    /** The exact instruction/command the run executed, bounded at write time. */
    val instruction: String,
    /** Real TaskOutcome name — VERIFIED/ACTION_VERIFIED/RESPONDED/UNVERIFIED/NEEDS_USER/FAILED/CANCELLED/STOPPED. */
    val status: String,
    /** reason + summary of the honest receipt, bounded at write time. */
    val receipt: String,
    val startedAt: Long,
    val endedAt: Long,
)