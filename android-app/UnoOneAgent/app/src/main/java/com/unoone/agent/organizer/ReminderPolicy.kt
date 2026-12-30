package com.unoone.agent.organizer

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit

enum class ReminderRecurrence { NONE, DAILY, WEEKLY, WEEKDAYS, MONTHLY }

data class ReminderSchedule(val date: LocalDate, val time: LocalTime, val zone: ZoneId, val recurrence: ReminderRecurrence) {
    fun first(): ZonedDateTime = ReminderPolicy.resolve(date.atTime(time), zone)
    fun preview(): String = "${first()} · ${recurrence.name.lowercase()}" +
        if (first().toLocalDateTime() != date.atTime(time)) " · DST gap shifted forward" else ""
}

/** Fixed named timezone, not floating device time. Gap: shift by transition duration.
 * Overlap: choose earlier offset once. Weekly: original weekday; weekdays: Mon–Fri; monthly: the anchor's day
 * of the month (the last day when the month is shorter); snooze never changes anchor.
 * Missed occurrences coalesce to one attempt, then next future occurrence (no catch-up storm).
 */
object ReminderPolicy {
    fun resolve(local: LocalDateTime, zone: ZoneId): ZonedDateTime =
        local.atZone(zone).withEarlierOffsetAtOverlap()

    fun next(schedule: ReminderSchedule, after: Instant): Long? {
        if (schedule.recurrence == ReminderRecurrence.NONE) return null
        val localToday = after.atZone(schedule.zone).toLocalDate()
        // Start at today (or the anchor, if that is still ahead): never iterates missed years.
        var date = if (localToday.isBefore(schedule.date)) schedule.date else localToday
        val anchorDay = schedule.date.dayOfMonth
        fun matches(d: LocalDate): Boolean = when (schedule.recurrence) {
            ReminderRecurrence.DAILY -> true
            ReminderRecurrence.WEEKLY -> d.dayOfWeek == schedule.date.dayOfWeek
            ReminderRecurrence.WEEKDAYS -> d.dayOfWeek != java.time.DayOfWeek.SATURDAY && d.dayOfWeek != java.time.DayOfWeek.SUNDAY
            // The 31st in a 30-day month (or the 29th–31st in February) falls on that month's last day.
            ReminderRecurrence.MONTHLY -> d.dayOfMonth == minOf(anchorDay, d.lengthOfMonth())
            ReminderRecurrence.NONE -> false
        }
        // At most ~2 months of days are looked at (monthly), a week for weekly, a few for the rest.
        repeat(64) {
            if (matches(date)) {
                val candidate = resolve(date.atTime(schedule.time), schedule.zone).toInstant()
                if (candidate.isAfter(after)) return candidate.toEpochMilli()
            }
            date = date.plusDays(1)
        }
        error("Could not resolve next occurrence")
    }

    fun parse(date: String, time: String, zone: String, recurrence: String): ReminderSchedule =
        ReminderSchedule(LocalDate.parse(date.trim()), LocalTime.parse(time.trim()), ZoneId.of(zone.trim()), ReminderRecurrence.valueOf(recurrence))

    fun allowed(enabled: Boolean, optedIn: Boolean, notificationsAllowed: Boolean, capturedGeneration: Long, currentGeneration: Long): Boolean =
        enabled && optedIn && notificationsAllowed && capturedGeneration == currentGeneration

    fun title(raw: String): String {
        val value = raw.trim()
        require(value.isNotEmpty() && value.length <= 160) { "Use a reminder title of 1–160 characters" }
        return value // Intentionally inert, including text that resembles commands.
    }
}
