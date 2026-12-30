package com.unoone.agent.storage.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * The assistant sweep's runtime state — a single fixed-id row. Holds the per-source intake
 * cursors (the WhatsApp lane consumes notification_events from [waCursor] onward, so a crash
 * mid-sweep re-derives from the last committed cursor exactly like the desktop sweep discipline),
 * the alert preferences (quiet hours, hourly cap) and the digest alert bookkeeping (hourly cap
 * window + last digest time). Device-local runtime state; losing it only re-reads recent events.
 */
@Entity(tableName = "assistant_runtime")
data class AssistantRuntimeEntity(
    /** Always "runtime" — exactly one row. */
    @PrimaryKey val id: String,
    /** Last consumed notification_events.id for the assistant message lanes (0 = none yet). */
    val waCursor: Long,
    /** AssistantPrefs JSON (enabled, quietStartMinute, quietEndMinute, maxAlertsPerHour, alertLeadMinutes). */
    val prefsJson: String,
    /** Digest alert state JSON (alertsThisHour, hourWindowStart, lastDigestAt). */
    val digestStateJson: String,
    val lastSweepAt: Long = 0,
    val sweeps: Long = 0,
    /** Human-readable note about the last sweep (honest skip reasons, e.g. quiet hours). */
    val lastNote: String = "",
)