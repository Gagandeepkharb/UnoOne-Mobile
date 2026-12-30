package com.unoone.agent.organizer

import com.unoone.agent.life.WhenParser
import com.unoone.agent.storage.entity.LocalReminderEntity
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * How the Reminders screen is laid out and worded: what needs the owner first, then today, tomorrow,
 * later, and what is finished. Plain logic, so the order and every sentence on the screen are tested.
 */
object ReminderBoard {
    enum class Section(val title: String) {
        NEEDS_YOU("Needs you"), TODAY("Today"), TOMORROW("Tomorrow"), LATER("Later"), FINISHED("Finished")
    }

    data class Item(val row: LocalReminderEntity, val whenLine: String, val note: String?, val open: Boolean)

    private const val LATE_MS = 2 * 60_000L
    private fun local(ms: Long, zone: ZoneId): LocalDateTime = LocalDateTime.ofInstant(Instant.ofEpochMilli(ms), zone)

    fun repeatWords(recurrence: String): String? = when (recurrence) {
        "DAILY" -> "every day"; "WEEKDAYS" -> "weekdays"; "WEEKLY" -> "every week"; "MONTHLY" -> "every month"; else -> null
    }

    /** What happened to it, in words the owner would use — or null when it is simply waiting for its time. */
    fun note(row: LocalReminderEntity, now: Long, zone: ZoneId): String? {
        fun clock(ms: Long) = WhenParser.clock(local(ms, zone).toLocalTime())
        return when (row.state) {
            "NOTIFIED" -> "Sent to Android at ${row.notifiedAt?.let(::clock) ?: "an unknown time"} — not marked done"
            "UNKNOWN" -> "It may not have been shown"
            "BLOCKED" -> "Could not be shown"
            "CLAIMED" -> "Delivery started; not yet confirmed"
            "DONE" -> if (row.outcome.startsWith("Closed by UnoOne")) "Closed by itself: ${row.outcome.substringAfter(": ", "")}".trimEnd(':', ' ')
                else "Done" + (row.completedAt?.let { " at ${clock(it)}" } ?: "")
            "CANCELLED" -> "Cancelled"
            else -> if (row.dueAt < now - LATE_MS) "Was due and has not been shown yet"
                else if (row.outcome.startsWith("Closed by UnoOne")) "The last one closed by itself: ${row.outcome.substringAfter(": ", "")}".trimEnd(':', ' ')
                else null
        }
    }

    fun whenLine(row: LocalReminderEntity, now: Long, zone: ZoneId): String =
        WhenParser.say(local(row.dueAt, zone), local(now, zone)).replaceFirstChar { it.uppercase() } + (repeatWords(row.recurrence)?.let { " · $it" } ?: "")

    fun sections(rows: List<LocalReminderEntity>, now: Long, zone: ZoneId, finishedShown: Int = 15): List<Pair<Section, List<Item>>> {
        val today = local(now, zone).toLocalDate()
        fun item(r: LocalReminderEntity) = Item(r, whenLine(r, now, zone), note(r, now, zone), r.state !in setOf("DONE", "CANCELLED"))
        val grouped = rows.groupBy { r ->
            val day = local(r.dueAt, zone).toLocalDate()
            when {
                r.state == "DONE" || r.state == "CANCELLED" -> Section.FINISHED
                r.state != "READY" || r.dueAt < now - LATE_MS -> Section.NEEDS_YOU
                day == today -> Section.TODAY
                day == today.plusDays(1) -> Section.TOMORROW
                else -> Section.LATER
            }
        }
        return Section.entries.mapNotNull { s ->
            val list = grouped[s].orEmpty()
            val ordered = if (s == Section.FINISHED) list.sortedByDescending { it.updatedAt }.take(finishedShown) else list.sortedBy { it.dueAt }
            if (ordered.isEmpty()) null else s to ordered.map(::item)
        }
    }

    /** The one line at the top of the screen: whether a reminder will really reach the owner. */
    fun status(unoOneOn: Boolean, notificationsAllowed: Boolean, pausedByOwner: Boolean, exactAlarms: Boolean = true): String = when {
        !unoOneOn -> "UnoOne is switched off, so no reminder is shown until you switch it on."
        !notificationsAllowed -> "Notifications are off for UnoOne. Reminders are saved but cannot be shown."
        pausedByOwner -> "Paused by you. Reminders are saved but not shown until you resume."
        !exactAlarms -> "Exact alarms are unavailable. A reminder may ring some minutes late. Battery restrictions can delay it further."
        else -> "On. Exact alarms are allowed. Battery restrictions can delay reminders, and silent mode or Do Not Disturb can mute them."
    }
    const val OFF_EMPTY = "UnoOne is switched off. Your reminders are kept, and show here again when you switch it on."
    const val EMPTY = "Nothing to remember yet. Type or say it in one sentence — \"remind me to call the bank tomorrow at 5\"."
}
