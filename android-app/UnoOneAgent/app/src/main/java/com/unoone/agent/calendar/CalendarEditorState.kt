package com.unoone.agent.calendar

/** Foreground-only UI data. Calendar ID is null until an actual returned row is chosen. */
internal data class CalendarEditorState(
    val calendars: List<NativeCalendar> = emptyList(),
    val selected: NativeCalendar? = null,
    val events: List<NativeEvent> = emptyList(),
    val original: NativeEvent? = null,
    val review: CalendarReview? = null,
    val probeReview: CalendarProbeReview? = null,
    val availability: CalendarAvailability? = null,
    val result: NativeCalendarResult? = null,
)
