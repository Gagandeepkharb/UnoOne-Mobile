package com.unoone.agent.execution

import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Today's read-only window uses the device clock zone, not the explicit-timezone policy for
 * proposed event times. Advance the local date, never add a fixed 24 hours across DST. */
internal data class CalendarDayWindow(val date: LocalDate, val zone: ZoneId, val start: Instant, val end: Instant) {
    val startMs: Long get() = start.toEpochMilli()
    val endMs: Long get() = end.toEpochMilli()
    fun overlaps(eventStartMs: Long, eventEndMs: Long): Boolean =
        eventStartMs < endMs && eventEndMs > startMs

    fun report(): String = "today ($date); timezone=${zone.id}; " +
        "window=[${start.atZone(zone)}, ${end.atZone(zone)}); UTC=$start/$end (end exclusive)"

    companion object {
        fun today(clock: Clock): CalendarDayWindow {
            val zone = clock.zone
            val date = clock.instant().atZone(zone).toLocalDate()
            return CalendarDayWindow(date, zone, date.atStartOfDay(zone).toInstant(),
                date.plusDays(1).atStartOfDay(zone).toInstant())
        }
    }
}
