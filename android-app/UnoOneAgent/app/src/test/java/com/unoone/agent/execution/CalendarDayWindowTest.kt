package com.unoone.agent.execution

import org.junit.Assert.*
import org.junit.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

class CalendarDayWindowTest {
    private fun window(now: String, zone: String = "America/New_York") =
        CalendarDayWindow.today(Clock.fixed(Instant.parse(now), ZoneId.of(zone)))

    @Test fun springForwardDayHas23HoursNot24HoursFromNow() {
        val day = window("2026-03-08T18:00:00Z")
        assertEquals(Instant.parse("2026-03-08T05:00:00Z"), day.start)
        assertEquals(Instant.parse("2026-03-09T04:00:00Z"), day.end)
        assertEquals(23L, Duration.between(day.start, day.end).toHours())
        assertTrue(day.report().contains("timezone=America/New_York"))
        assertTrue(day.report().contains("end exclusive"))
    }

    @Test fun fallBackDayHas25Hours() {
        val day = window("2026-11-01T18:00:00Z")
        assertEquals(Instant.parse("2026-11-01T04:00:00Z"), day.start)
        assertEquals(Instant.parse("2026-11-02T05:00:00Z"), day.end)
        assertEquals(25L, Duration.between(day.start, day.end).toHours())
    }

    @Test fun localDateCanDifferFromUtcDateAndCrossYear() {
        val day = window("2026-12-31T23:30:00Z", "Asia/Kolkata")
        assertEquals("2027-01-01", day.date.toString())
        assertEquals(Instant.parse("2026-12-31T18:30:00Z"), day.start)
        assertEquals(Instant.parse("2027-01-01T18:30:00Z"), day.end)
    }

    @Test fun midnightAdvancesToNextDayExactly() {
        val before = window("2026-03-09T03:59:59.999Z")
        val after = window("2026-03-09T04:00:00Z")
        assertEquals(before.end, after.start)
        assertEquals("2026-03-09", after.date.toString())
        assertEquals(Instant.parse("2026-03-10T04:00:00Z"), after.end)
    }

    @Test fun adjacentEventsAreExcludedButEarlierTodayAndOvernightEventsRemain() {
        val day = window("2026-03-08T18:00:00Z")
        assertFalse(day.overlaps(day.startMs - 1000, day.startMs))
        assertFalse(day.overlaps(day.endMs, day.endMs + 1000))
        assertTrue(day.overlaps(day.startMs, day.startMs + 1000))
        assertTrue(day.overlaps(day.startMs - 1000, day.startMs + 1000))
        assertTrue(day.overlaps(day.endMs - 1000, day.endMs + 1000))
    }

    @Test fun leapDayEndsAtNextLocalDate() {
        val day = window("2028-02-29T12:00:00Z", "UTC")
        assertEquals(Instant.parse("2028-02-29T00:00:00Z"), day.start)
        assertEquals(Instant.parse("2028-03-01T00:00:00Z"), day.end)
    }
}
