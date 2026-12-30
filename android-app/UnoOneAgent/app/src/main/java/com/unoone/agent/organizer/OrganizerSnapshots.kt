package com.unoone.agent.organizer

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import com.unoone.agent.core.runtime.AgentRuntimeGate
import com.unoone.agent.core.runtime.GlobalTaskCancellation
import com.unoone.agent.notifications.NotificationIntake
import com.unoone.agent.storage.db.UnoOneDatabase
import com.unoone.agent.storage.entity.NotificationEventEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId

/** Ranking is a visible lexical hint, NOT verification, sender priority, or an instruction. */
object OrganizerUrgency {
    data class Ranked(val row: NotificationEventEntity, val rank: Int, val reason: String)
    fun rank(rows: List<NotificationEventEntity>, now: Long): List<Ranked> = rows.map { row ->
        val text = "${row.title} ${row.text}".lowercase(java.util.Locale.ROOT)
        val urgent = Regex("\\b(urgent|asap|security alert|emergency)\\b").containsMatchIn(text)
        val recent = row.postedAt <= now && now - row.postedAt <= 60 * 60 * 1000
        Ranked(row, if (urgent) 2 else if (recent) 1 else 0,
            if (urgent) "Contains urgency words; unverified" else if (recent) "Posted within the last hour" else "Older captured notification")
    }.sortedWith(compareByDescending<Ranked> { it.rank }.thenByDescending { it.row.postedAt }.thenByDescending { it.row.id })
}

data class OrganizerBriefing(val kind: String, val capturedAt: Long, val zoneId: String, val sections: List<String>) {
    fun text(): String = "$kind · ${Instant.ofEpochMilli(capturedAt).atZone(ZoneId.of(zoneId))}\n\n" + sections.joinToString("\n\n")
}

/** Manually invoked, deterministic, read-only snapshots. No model, completion inference,
 * automatic carryover, reply, dismissal, contact mutation, or external calendar writes.
 */
class OrganizerSnapshots(private val context: Context, private val db: UnoOneDatabase) {
    suspend fun daily(evening: Boolean, zone: ZoneId = ZoneId.systemDefault(), generation: Long = GlobalTaskCancellation.generation): OrganizerBriefing {
        return withContext(Dispatchers.IO) {
            checkBoundary(generation)
            val now = System.currentTimeMillis()
            val date = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
            val start = date.atStartOfDay(zone).toInstant().toEpochMilli()
            val end = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            val sections = mutableListOf<String>()
            sections += calendar(start, end, zone)
            checkBoundary(generation)
            sections += notifications(now, start, zone)
            checkBoundary(generation)
            sections += try {
                val rows = db.localReminderDao().snapshot()
                val active = rows.filter { it.state !in setOf("DONE", "CANCELLED") && it.dueAt < end }
                val completed = rows.filter { (it.completedAt ?: Long.MIN_VALUE) in start until end }
                val unacknowledged = rows.filter {
                    val posted = it.notifiedAt
                    posted != null && posted in start until end && (it.completedAt ?: Long.MIN_VALUE) < posted && it.state !in setOf("DONE", "CANCELLED")
                }
                "LOCAL REMINDERS · encrypted device rows (up to 500; not a completion history)\n" +
                    (if (evening) {
                        "Explicit user Done recorded today: ${completed.size}. Delivery is not completion.\n" +
                            completed.take(20).joinToString("\n") { "User marked done: ${it.title} · ${Instant.ofEpochMilli(it.completedAt!!).atZone(zone)}" } + "\n" +
                            "OS notification submitted today without subsequent user Done: ${unacknowledged.size} (visibility unknown).\n" +
                            unacknowledged.take(20).joinToString("\n") { "No user Done since submission: ${it.title}" } + "\n" +
                            "Still active through today: ${active.size}. No carryover was performed.\n" +
                            active.take(30).joinToString("\n") { "${it.title} · ${it.state} · due ${Instant.ofEpochMilli(it.dueAt).atZone(ZoneId.of(it.zoneId))}" }
                    } else {
                        "Active due/overdue through today: ${active.size}.\n" + active.take(30).joinToString("\n") {
                            "${it.title} · ${it.state} · ${Instant.ofEpochMilli(it.dueAt).atZone(ZoneId.of(it.zoneId))}"
                        }
                    }) + if (active.size > 30 || completed.size > 20 || unacknowledged.size > 20) "\nDisplay truncated; open reminders for more." else ""
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { "LOCAL REMINDERS · unavailable / unknown; nothing inferred complete" }
            checkBoundary(generation)
            OrganizerBriefing(if (evening) "Evening review" else "Morning agenda", now, zone.id, sections)
        }
    }

    private fun checkBoundary(generation: Long) {
        check(AgentRuntimeGate.isEnabled() && generation == GlobalTaskCancellation.generation) { "Snapshot stopped; regenerate explicitly" }
    }

    private fun calendar(start: Long, end: Long, zone: ZoneId): String {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED)
            return "CALENDAR · permission not granted; availability unknown, not free"
        return try {
            val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().apply {
                ContentUris.appendId(this, start); ContentUris.appendId(this, end)
            }.build()
            val projection = arrayOf(CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.END, CalendarContract.Instances.ALL_DAY)
            val cursor = context.contentResolver.query(uri, projection, null, null, "begin ASC")
                ?: return "CALENDAR · provider returned no cursor; availability unknown"
            val lines = mutableListOf<String>()
            var truncated = false
            cursor.use {
                while (it.moveToNext()) {
                    if (lines.size == 50) { truncated = true; break }
                    if (it.isNull(1) || it.isNull(2) || it.getLong(2) <= it.getLong(1)) error("Invalid event time")
                    val label = it.getString(0).orEmpty().take(160).ifBlank { "(Untitled event)" }
                    lines += if (it.getInt(3) == 1) "$label · all-day calendar instance" else
                        "$label · ${Instant.ofEpochMilli(it.getLong(1)).atZone(zone)} – ${Instant.ofEpochMilli(it.getLong(2)).atZone(zone)}"
                }
            }
            "CALENDAR · device provider; authorized visible calendars only; local day in ${zone.id}\n" +
                if (lines.isEmpty()) "No events returned for this day (not a guarantee all calendars are synced)." else
                    lines.joinToString("\n") + if (truncated) "\nPartial: first 50 instances only; remaining availability unknown." else ""
        } catch (_: Exception) { "CALENDAR · read failed/revoked; availability unknown, not free" }
    }

    private suspend fun notifications(now: Long, start: Long, zone: ZoneId): String {
        if (!NotificationIntake.isGranted(context)) return "NOTIFICATIONS · listener access not granted; retained rows not read; urgency unknown"
        return try {
            // ONLY read-only DAO methods. Capture permission grants no action/send authority.
            val recent = db.notificationEventDao().recent(100)
            val rows = recent.filter { it.postedAt in start..now }
            val ranked = OrganizerUrgency.rank(rows, now).take(8)
            "NOTIFICATIONS · today's captured rows from newest 100, showing up to 8; not inbox/all history\n" +
                if (ranked.isEmpty()) "No captured rows in this bound; notifications elsewhere are unknown." else
                    ranked.joinToString("\n") {
                        "${it.row.packageName} · ${Instant.ofEpochMilli(it.row.postedAt).atZone(zone)} · ${it.reason}\n${it.row.title.take(160)}: ${it.row.text.take(300)}"
                    }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { "NOTIFICATIONS · read unavailable; urgency unknown" }
    }
}
