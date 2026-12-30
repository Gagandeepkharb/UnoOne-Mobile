package com.unoone.agent.life

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * "What's on my calendar tomorrow?" answered from the calendars on this phone (2026-11-29).
 * Before this only the exact words "read my calendar" / "check my calendar" worked, only for
 * today, and the spoken answer was a count with no events in it. Reads only; adding an event
 * stays with the reviewed calendar lane. Pure and JVM-tested.
 */
object CalendarAsk {
    data class Ask(val from: LocalDate, val days: Int)
    data class Event(val title: String, val start: Long, val end: Long, val allDay: Boolean)

    private fun rx(p: String) = Regex(p, RegexOption.IGNORE_CASE)
    private const val MONTH = "(?:jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?|sep(?:t(?:ember)?)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)"
    private const val WEEKDAY = "(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday)"
    /** The days this lane can read. Anything else ("yesterday", "next month", "on the 5th") is not matched, so nothing is guessed. */
    private const val DAY = "(?:(?:for|on)\\s+)?(?:(?:the\\s+)?day\\s+after\\s+tomorrow|today|tomorrow|tonight|this\\s+week|next\\s+week|(?:this\\s+|next\\s+|the\\s+)?weekend|" +
        "(?:this\\s+|next\\s+)?$WEEKDAY|(?:the\\s+)?\\d{1,2}(?:st|nd|rd|th)?\\s+(?:of\\s+)?$MONTH|$MONTH\\s+\\d{1,2}(?:st|nd|rd|th)?|aaj|kal|parso[n]?)"
    private const val NOUN = "(?:meetings?|events?|appointments?)"
    private const val BOOK = "(?:calend[ae]r|schedule|agenda)"
    /**
     * The whole sentence must be one of these shapes. Each has an owner anchor — "my", "I", or the
     * calendar itself — so "what events led to the war", "the train schedule" or "my meeting went
     * badly" never read the calendar.
     */
    private val shapes = listOf(
        "(?:show|read|check|show me|read out) (today|tomorrow)(?:'s|s)? (?:$BOOK|$NOUN)",
        "(आज|कल) (?:की |का |के )?(?:मीटिंग|मीटिंग्स|कैलेंडर|बैठक)(?: बताओ| दिखाओ| क्या है| हैं)?",
        "(আজি|কাইলৈ) (?:মোৰ )?(?:সভা|মিটিং|কেলেণ্ডাৰ)(?: দেখুওৱা| কি আছে)?",
        "(?:(?:check|read|read\\s+out|show|show\\s+me|see|tell\\s+me|what(?:'s|\\s+is)(?:\\s+there)?\\s+(?:on|in)|what\\s+do\\s+i\\s+have\\s+on|anything\\s+on|is\\s+there\\s+anything\\s+on)\\s+)?my\\s+$BOOK(?:\\s+(?:for|on))?(?:\\s+($DAY))?(?:\\s+look\\s+like)?",
        "(?:(?:check|read|show(?:\\s+me)?)\\s+)?(?:the\\s+)?calend[ae]r(?:\\s+($DAY))?",
        "what(?:'s|\\s+is)\\s+my\\s+$BOOK(?:\\s+like)?(?:\\s+($DAY))?",
        "(?:what|which|how\\s+many)\\s+$NOUN\\s+(?:do|have)\\s+i\\s+(?:have|got)(?:\\s+(?:scheduled|planned|lined\\s+up))?(?:\\s+($DAY))?",
        "what(?:'s|\\s+is|\\s+are)\\s+my\\s+$NOUN(?:\\s+($DAY))?",
        "(?:do\\s+i\\s+have|have\\s+i\\s+got|any)(?:\\s+(?:any|a|an|some))?\\s+$NOUN(?:\\s+(?:scheduled|planned|lined\\s+up))?(?:\\s+($DAY))?",
        "am\\s+i\\s+(?:free|busy|available)(?:\\s+($DAY))?(?:\\s+(?:in\\s+the\\s+)?(?:morning|afternoon|evening))?",
        "(?:do\\s+i\\s+have|have\\s+i\\s+got)\\s+(?:anything|something)(?:\\s+(?:on|planned|scheduled|lined\\s+up))?\\s+($DAY)",
        "(?:do\\s+i\\s+have|have\\s+i\\s+got|is\\s+there)\\s+(?:anything|something)\\s+on\\s+my\\s+$BOOK(?:\\s+($DAY))?",
        "what(?:'s|\\s+is)\\s+on\\s+($DAY)", "what\\s+do\\s+i\\s+have(?:\\s+on)?\\s+($DAY)",
        "(?:my\\s+)?$NOUN\\s+($DAY)", "(?:(?:tell\\s+me|show\\s+me|read(?:\\s+out)?|list|check)\\s+)?my\\s+$NOUN(?:\\s+($DAY))?",
        "(aaj|kal)(?:\\s+(?:ki|ka|ke|koi))?\\s+(?:meetings?|calend[ae]r)(?:\\s+(?:hai|hain|batao|dikhao))?", "mer[ai]\\s+(?:calend[ae]r|meetings?)(?:\\s+(?:batao|dikhao))?(?:\\s+($DAY))?"
    ).map { rx("^(?:please\\s+|hey\\s+|ok\\s+|can\\s+you\\s+|could\\s+you\\s+)?(?:$it)$") }
    private val months = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
    private val weekdays = listOf("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday")
    private val dayMonth = rx("\\b(\\d{1,2})(?:st|nd|rd|th)?\\s+(?:of\\s+)?($MONTH)\\b")
    private val monthDay = rx("\\b($MONTH)\\s+(\\d{1,2})(?:st|nd|rd|th)?\\b")

    fun parse(input: String, today: LocalDate = LocalDate.now()): Ask? {
        val text = input.trim().replace('\u2019', '\'').replace(Regex("\\s+"), " ").trimEnd('?', '.', '!', ' ')
        if (text.isEmpty() || text.length > 90) return null
        val match = shapes.firstNotNullOfOrNull { it.matchEntire(text) } ?: return null
        val low = (match.groupValues.drop(1).firstOrNull { it.isNotEmpty() } ?: "").lowercase(Locale.ROOT)
        if (low == "कल" || low == "কাইলৈ") return Ask(today.plusDays(1), 1)
        if (low.isEmpty()) return Ask(today, 1)
        fun dated(day: Int, month: String): LocalDate? {
            val m = months.indexOf(month.take(3).lowercase(Locale.ROOT)) + 1
            if (m < 1) return null
            val thisYear = runCatching { LocalDate.of(today.year, m, day) }.getOrNull() ?: return null
            return if (thisYear.isBefore(today)) runCatching { LocalDate.of(today.year + 1, m, day) }.getOrNull() else thisYear
        }
        // A date that does not exist ("30 feb") is not answered for some other day.
        dayMonth.find(low)?.let { m -> return dated(m.groupValues[1].toInt(), m.groupValues[2])?.let { Ask(it, 1) } }
        monthDay.find(low)?.let { m -> return dated(m.groupValues[2].toInt(), m.groupValues[1])?.let { Ask(it, 1) } }
        if (rx("\\bnext\\s+week\\b").containsMatchIn(low)) return Ask(today.plusDays((8 - today.dayOfWeek.value).toLong()), 7)
        if (rx("\\bthis\\s+week\\b").containsMatchIn(low)) return Ask(today, 7)
        if (rx("\\bweekend\\b").containsMatchIn(low)) {
            val next = rx("\\bnext\\b").containsMatchIn(low)
            return when {
                today.dayOfWeek.value == 7 && !next -> Ask(today, 1)
                today.dayOfWeek.value >= 6 && next -> Ask(today.plusDays((13 - today.dayOfWeek.value).toLong()), 2)
                else -> Ask(today.plusDays((6 - today.dayOfWeek.value).toLong()), 2)
            }
        }
        if (rx("\\bday\\s+after\\s+tomorrow\\b|\\bparso[n]?\\b").containsMatchIn(low)) return Ask(today.plusDays(2), 1)
        if (rx("\\btomorrow\\b|\\bkal\\b").containsMatchIn(low)) return Ask(today.plusDays(1), 1)
        weekdays.indexOfFirst { rx("\\b$it\\b").containsMatchIn(low) }.takeIf { it >= 0 }?.let { index ->
            var ahead = ((index + 1 - today.dayOfWeek.value) + 7) % 7
            if (ahead == 0 && rx("\\bnext\\b").containsMatchIn(low)) ahead = 7
            return Ask(today.plusDays(ahead.toLong()), 1)
        }
        return Ask(today, 1)
    }

    private val dateFmt = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)
    private val timeFmt = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)
    fun dayLabel(date: LocalDate, today: LocalDate): String = when (date) {
        today -> "today"; today.plusDays(1) -> "tomorrow"
        // A date that has just passed is read as next year's: the year is said so that is never a surprise.
        else -> "on ${date.format(dateFmt)}" + (if (date.year != today.year) " ${date.year}" else "")
    }
    private fun line(event: Event, zone: ZoneId): String =
        if (event.allDay) "all day — ${event.title}"
        else "${Instant.ofEpochMilli(event.start).atZone(zone).toLocalTime().format(timeFmt)} — ${event.title}"

    /** [events] must already be limited to the asked window and sorted by start. */
    fun say(ask: Ask, events: List<Event>, today: LocalDate, zone: ZoneId): String {
        val shown = events.take(MAX)
        val more = if (events.size > shown.size) "\n…and ${events.size - shown.size} more." else ""
        if (ask.days == 1) {
            val label = dayLabel(ask.from, today)
            if (events.isEmpty()) return "Nothing is on your calendar $label. (I looked in the calendars on this phone.)"
            val head = "You have ${events.size} ${if (events.size == 1) "thing" else "things"} $label."
            return head + "\n" + shown.joinToString("\n") { line(it, zone) } + more
        }
        val until = ask.from.plusDays(ask.days - 1L)
        val span = "${ask.from.format(dateFmt)} to ${until.format(dateFmt)}"
        if (events.isEmpty()) return "Nothing is on your calendar from $span. (I looked in the calendars on this phone.)"
        val lines = shown.map { e ->
            // An all-day event is stored at UTC midnight; reading it in the phone's zone would show the wrong day east or west of UTC.
            val day = Instant.ofEpochMilli(e.start).atZone(if (e.allDay) ZoneId.of("UTC") else zone).toLocalDate()
            "${day.format(dateFmt)}, ${line(e, zone)}"
        }
        return "You have ${events.size} ${if (events.size == 1) "thing" else "things"} from $span.\n" + lines.joinToString("\n") + more
    }

    /** What is spoken: the count and the first few, not the whole list. */
    fun spoken(full: String): String = full.lines().let { lines ->
        if (lines.size <= 4) full.replace("\n", ". ") else lines.take(4).joinToString(". ") + ". The rest is on screen."
    }

    const val MAX = 12
    const val NEEDS_ACCESS = "I can't see your calendar yet. I've opened the permission question — tap Allow, and I'll read it out."
    const val REFUSED = "Calendar access was not allowed, so I can't tell what is on your calendar. Ask again and tap Allow when you want me to read it."
    const val UNKNOWN = "I couldn't read the calendar just now, so I can't say what is on it. Please ask again."
    const val NOT_SHOWN = "I can't see your calendar yet, and I got no answer to the permission question — it may not have appeared. Open UnoOne and ask again."
    const val SWITCHED_OFF = "Calendar access is switched off for UnoOne. I've opened UnoOne's page in the phone's Settings: tap Permissions, Calendar, Allow — then ask again."
    const val NO_CALENDAR = "There is no calendar on this phone that I can read, so I can't say what you have. Add your account in the Calendar app, then ask again."
}
