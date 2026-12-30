package com.unoone.agent.life

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import java.util.Locale

/**
 * The day planner (2026-11-30): add a meeting by saying it, ask whether a time is free, find a
 * free slot, find clashes. Pure rules; the phone's calendar is read and opened by QuickAnswers.
 * Nothing is written to the calendar from here: an added event opens the Calendar app's own
 * screen with everything filled in, and the owner presses save.
 * A sentence this does not fully understand returns null, or says exactly what is missing.
 */
object DayPlan {
    sealed interface Ask {
        data class Add(val title: String, val at: LocalDateTime, val minutes: Int, val assumed: List<String>) : Ask
        data class FreeAt(val at: LocalDateTime, val minutes: Int) : Ask
        data class FreeSlots(val day: LocalDate, val minutes: Int) : Ask
        data class Clashes(val from: LocalDate, val days: Int) : Ask
        data class CannotTell(val why: String) : Ask
    }

    private fun rx(p: String) = Regex(p, RegexOption.IGNORE_CASE)
    private const val KINDS = "meeting|event|call|appointment|lunch|dinner|breakfast|coffee|catch-?up|interview|review|session|class|visit|demo|standup|stand-up"
    private val lead = rx("^(?:(?:please|kindly|just|hey|ok|okay|can\\s+you|could\\s+you|will\\s+you|i\\s+want\\s+to|i\\s+need\\s+to)\\s+)+")
    /** "put / fix / make / plan" are everyday verbs ("make a call", "plan a visit"); they add an event only for a meeting or an appointment. */
    private val add = rx("^(?:(?:add|schedule|create|book|set\\s+up|arrange)\\s+(?:a\\s+|an\\s+|my\\s+|the\\s+)?(?:new\\s+)?($KINDS)|" +
        "(?:put|fix|make|plan)\\s+(?:a\\s+|an\\s+)(?:new\\s+)?(meeting|appointment))\\b(.*)$")
    /** What may follow the kind of event: who, what it is called, or when. "a meeting time", "an event listener", "a session token" are other things. */
    private val goesOn = rx("^(?:$|\\s+(?:with|called|named|titled|about|regarding|on|at|in|for|(?:to|into)\\s+(?:my\\s+|the\\s+)?calendar|tomorrow|today|tonight|day\\s+after|next|this|by|every|each|daily|" +
        "monday|tuesday|wednesday|thursday|friday|saturday|sunday|mon|tue|wed|thu|fri|sat|sun|\\d)\\b)")
    /** "a meeting room", "an event page", "a demo account": the thing asked for is not a calendar entry. */
    private val notAnEvent = rx("^\\s+(?:rooms?|pages?|accounts?|tables?|actions?|reservations?|links?|invites?|invitations?|notes|minutes|agenda|requests?|tickets?|" +
        "forms?|apps?|lists?|recordings?|planner|schedule|for\\s+\\d+\\s+(?:people|students|persons|guests))\\b")
    private val toCalendar = rx("\\s+(?:to|in|on|into)\\s+(?:my\\s+|the\\s+)?calendar\\b")
    private val length = rx("\\bfor\\s+(?:(\\d{1,3})\\s*(?:hours?|hrs?)\\s+(?:and\\s+)?(\\d{1,2})\\s*(?:minutes?|mins?)|(\\d{1,2})\\s+and\\s+a\\s+half\\s+hours?|" +
        "(an|one)\\s+hour\\s+and\\s+a\\s+half|(\\d{1,3})(\\.5)?\\s*(hours?|hrs?|minutes?|mins?)|(an|one|half\\s+an|two|three)\\s+hours?)\\b")
    /** What is left after the time and the length were read must not still hold a number or a span: that is a second time or a length that was not understood. */
    /** Numbers that belong to a title, not to a time: "Q3", "room 4", "5 people". */
    private val titleNumber = rx("\\b\\p{L}+\\d+\\b|\\b(?:room|floor|gate|cabin|hall|block|level|platform|batch)\\s+\\d+\\b|\\b\\d+\\s+(?:people|persons|guests|members|of\\s+us)\\b")
    private val money = rx("\\b\\d+\\s*(?:rupees?|rs\\.?|inr|bucks|dollars?)\\b|₹")
    private val monthName = rx("\\b(?:january|february|march|april|june|july|august|september|october|november|december|jan|feb|mar|apr|jun|jul|aug|sep|sept|oct|nov|dec)\\b")
    /** "add a team meeting…", "add a doctor appointment…": one or two plain words before the kind, taken only when a clock time is said. */
    private val addNamed = rx("^(?:add|schedule|create|book|set\\s+up|arrange)\\s+(?:a\\s+|an\\s+|my\\s+|the\\s+)?(?:new\\s+)?(\\p{L}+(?:\\s+\\p{L}+)?)\\s+(meeting|appointment|call|session|interview)\\b(.*)$")
    private val notAName = rx("\\b(?:to|for|of|the|and|in|on|at|with|my|your|a|an|new|it|this|that|me|us)\\b")
    private val unread = rx("\\d|\\b(?:whole|all|full|entire)\\s+day\\b|\\blast\\b|\\band\\s+a\\s+half\\b|\\bhalf\\b|\\b(?:to|till|until|between|from)\\s*$|^(?:to|till|until|between|from)\\b")
    private val freeAt = rx("^(?:(?:am\\s+i|will\\s+i\\s+be)\\s+(free|available|busy)|is\\s+my\\s+calendar\\s+(free|clear|open))\\b(.*)$")
    private val clockSaid = rx("\\bat\\s+\\d|\\d\\s*(?:am|pm|a\\.m|p\\.m)\\b|\\d[:.]\\d\\d|\\bnoon\\b|\\bmidnight\\b|\\bo'?clock\\b|\\bbaje\\b|\\bhalf\\s+past\\b|\\bquarter\\s+(?:past|to)\\b")
    private val freeSlots = rx("^(?:when\\s+am\\s+i\\s+free|when\\s+do\\s+i\\s+have\\s+(?:free\\s+)?time|find\\s+(?:me\\s+)?(?:a\\s+|an\\s+|some\\s+)?free\\s+(?:slot|time|hour|gap)|" +
        "(?:do\\s+i\\s+have\\s+)?any\\s+free\\s+(?:slots?|time|hours?)|what(?:'s|\\s+is)\\s+my\\s+free\\s+time|(?:what|which)\\s+(?:slots?|times?)\\s+(?:are|is)\\s+free)\\b(.*)$")
    private val clash = rx("^(?:do\\s+i\\s+have\\s+|are\\s+there\\s+|is\\s+there\\s+|check\\s+(?:for\\s+)?|find\\s+|show\\s+(?:me\\s+)?)?(?:any\\s+|a\\s+|my\\s+)?" +
        "(calendar\\s+|meeting\\s+|schedule\\s+)?(clash(?:es)?|conflicts?|overlaps?|double[\\s-]?book(?:ings?|ed)?)\\b(.*)$")
    private val weekdays = DayOfWeek.values().associateBy { it.name.lowercase(Locale.ROOT) }

    fun parse(input: String, now: LocalDateTime = LocalDateTime.now()): Ask? {
        val text = input.trim().trimEnd('.', '?', '!').replace(Regex("\\s+"), " ").replaceFirst(lead, "")
            .replaceFirst(rx("[,\\s]+(?:please|thanks|thank\\s+you)$"), "")
        if (text.length !in 6..200) return null
        add.matchEntire(text)?.let { return adding(it.groupValues[1].ifEmpty { it.groupValues[2] }, it.groupValues[3], now) }
        addNamed.matchEntire(text)?.let { m ->
            val name = m.groupValues[1]
            if (notAName.containsMatchIn(name) || !clockSaid.containsMatchIn(m.groupValues[3])) return null
            val made = adding(m.groupValues[2], m.groupValues[3], now) as? Ask.Add ?: return null
            return made.copy(title = (name.replaceFirstChar { it.titlecase(Locale.ROOT) } + " " + made.title.replaceFirstChar { it.lowercase(Locale.ROOT) }).take(100))
        }
        freeAt.matchEntire(text)?.let { m ->
            // Without a clock time this is "am I free on Friday": the calendar reader lists the day.
            if (!clockSaid.containsMatchIn(m.groupValues[3])) return null
            val (minutes, rest) = takeLength(m.groupValues[3])
            val at = WhenParser.parse(rest, now) ?: return null
            if (at.unclear || at.repeat != WhenParser.Repeat.NONE || at.rest.isNotBlank() || timeNotSaid(at)) return null
            if (at.past) return Ask.CannotTell("That time has already passed.")
            return Ask.FreeAt(at.at, minutes ?: 60)
        }
        freeSlots.matchEntire(text)?.let { m ->
            val (minutes, rest) = takeLength(m.groupValues[1])
            val day = day(rest, now.toLocalDate()) ?: return null
            return Ask.FreeSlots(day, minutes ?: 60)
        }
        clash.matchEntire(text)?.let { m ->
            val rest = m.groupValues[3].trim().lowercase(Locale.ROOT)
            val today = now.toLocalDate()
            val span = when {
                rest.isEmpty() -> null
                rx("^(?:this\\s+week|in\\s+my\\s+(?:calendar|schedule|week)|on\\s+my\\s+calendar)$").matches(rest) -> Ask.Clashes(today, 7)
                rest == "next week" -> Ask.Clashes(today.with(TemporalAdjusters.next(DayOfWeek.MONDAY)), 7)
                else -> day(rest, today)?.let { Ask.Clashes(it, 1) } ?: return null
            }
            // A bare "conflicts" or "any overlap" is not about the calendar unless it says so.
            val aboutCalendar = m.groupValues[1].isNotEmpty() || (m.groupValues[2].startsWith("double", ignoreCase = true) && !text.equals(m.groupValues[2], ignoreCase = true)) ||
                rx("\\bmy\\b|\\bdo\\s+i\\s+have\\b").containsMatchIn(text)
            return span ?: if (aboutCalendar) Ask.Clashes(today, 7) else null
        }
        return null
    }

    /** No clock time was said: only a day, or only "evening". An event is never placed on a guessed hour. */
    private fun timeNotSaid(at: WhenParser.Result): Boolean = at.assumed.any {
        it.startsWith("no time said") || rx("^(?:morning|afternoon|evening|night|tonight|first\\s+thing)\\s+→").containsMatchIn(it)
    }

    private fun a(kind: String) = (if (kind.first().lowercaseChar() in "aeiou") "an " else "a ") + kind.lowercase(Locale.ROOT)

    private fun adding(kind: String, tail: String, now: LocalDateTime): Ask? {
        // "add a dinner for 500 rupees to my expenses": money is not a calendar entry.
        if (notAnEvent.containsMatchIn(tail) || !goesOn.containsMatchIn(tail) || money.containsMatchIn(tail)) return null
        // "make a call to mom" is the dialler's, with or without a time.
        if (kind.equals("call", ignoreCase = true) && rx("^\\s+to\\b").containsMatchIn(tail)) return null
        val named = toCalendar.containsMatchIn(tail)
        val (minutes, rest) = takeLength(tail.replace(toCalendar, " "))
        // No day and no time anywhere: only a sentence that names the calendar is taken as an add.
        val at = WhenParser.parse(rest, now)
            ?: return if (named) Ask.CannotTell("I need the day and the time to add that. Say it like \"add a meeting with Rahul tomorrow at 5 pm\".") else null
        if (at.unclear) return Ask.CannotTell("I could not read the day or time in that, so I did not add anything. Say it like \"add ${a(kind)} tomorrow at 5 pm\".")
        if (at.repeat != WhenParser.Repeat.NONE) {
            return Ask.CannotTell("I can add one event at a time, not a repeating one. Add the first one, then set the repeat in your Calendar app.")
        }
        if (timeNotSaid(at)) return Ask.CannotTell("What time? Say it again with the time, for example \"add ${a(kind)} tomorrow at 5 pm\".")
        if (at.past) return Ask.CannotTell("That time has already passed, so I did not add anything.")
        val about = at.rest.trim().trim(',', '-', ':').trim()
        // A month name left over means the date was not understood ("31st November" does not exist): never moved to another day.
        if (monthName.containsMatchIn(about)) return Ask.CannotTell("I could not read that date, so I did not add anything. Say it like \"add ${a(kind)} on 5 December at 5 pm\".")
        if (unread.containsMatchIn(about.replace(titleNumber, " "))) {
            return Ask.CannotTell("I could not read all of that, so I did not add anything. Say one start time and a length, like \"add ${a(kind)} tomorrow at 3 pm for 90 minutes\".")
        }
        val name = kind.lowercase(Locale.ROOT).replaceFirstChar { it.titlecase(Locale.ROOT) }
        val title = when {
            about.isEmpty() -> name
            rx("^(?:called|named|titled)\\s+").containsMatchIn(about) -> about.replaceFirst(rx("^(?:called|named|titled)\\s+"), "")
            else -> "$name $about"
        }.replace(rx("\\s+(?:at|on|for)$"), "").take(100)
        return Ask.Add(title, at.at, minutes ?: 60, at.assumed)
    }

    /** "for 30 minutes", "for an hour and a half", "for 1 hour 30 minutes", "for 1.5 hours": the length and the sentence without it. */
    private fun takeLength(text: String): Pair<Int?, String> {
        val m = length.find(text) ?: return null to text.trim()
        val g = m.groupValues
        val minutes = when {
            g[1].isNotEmpty() -> g[1].toInt() * 60 + g[2].toInt()
            g[3].isNotEmpty() -> g[3].toInt() * 60 + 30
            g[4].isNotEmpty() -> 90
            g[5].isNotEmpty() -> {
                val hours = g[7].startsWith("h", ignoreCase = true)
                if (g[6].isNotEmpty() && !hours) return null to text.trim()
                if (hours) g[5].toInt() * 60 + (if (g[6].isNotEmpty()) 30 else 0) else g[5].toInt()
            }
            else -> when (g[8].lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")) {
                "half an" -> 30
                "two" -> 120
                "three" -> 180
                else -> 60
            }
        }
        if (minutes !in 5..720) return null to text.trim()
        return minutes to text.removeRange(m.range).replace(Regex("\\s+"), " ").trim()
    }

    /** today / tomorrow / a weekday ("on friday" said on a Friday is today); null when not one of those. */
    private fun day(text: String, today: LocalDate): LocalDate? {
        val t = text.trim().lowercase(Locale.ROOT).removePrefix("for ").removePrefix("on ").trim()
        return when {
            t.isEmpty() || t == "today" -> today
            t == "tomorrow" -> today.plusDays(1)
            t == "day after tomorrow" || t == "the day after tomorrow" -> today.plusDays(2)
            else -> weekdays[t]?.let { today.with(TemporalAdjusters.nextOrSame(it)) }
        }
    }

    // ── Reading a day ───────────────────────────────────────────────────────────────────
    /** Timed events that overlap [start]..[end]. All-day entries are not counted as busy time. */
    fun overlapping(events: List<CalendarAsk.Event>, start: Long, end: Long): List<CalendarAsk.Event> =
        events.filter { !it.allDay && it.start < end && it.end > start }.sortedBy { it.start }

    /** Pairs of timed events that overlap each other, earliest first. */
    fun clashes(events: List<CalendarAsk.Event>): List<Pair<CalendarAsk.Event, CalendarAsk.Event>> {
        // One event seen through two calendars is one event, however many others it overlaps.
        val timed = events.filter { !it.allDay && it.end > it.start }.distinctBy { Triple(it.title, it.start, it.end) }.sortedBy { it.start }
        val out = mutableListOf<Pair<CalendarAsk.Event, CalendarAsk.Event>>()
        for (i in timed.indices) for (j in i + 1 until timed.size) {
            if (timed[j].start >= timed[i].end) break
            // The same event shown by two calendars is not a clash with itself.
            if (timed[i].title == timed[j].title && timed[i].start == timed[j].start && timed[i].end == timed[j].end) continue
            out += timed[i] to timed[j]
        }
        return out
    }

    /** Gaps of at least [minutes] between [from] and [until] (milliseconds), earliest first. */
    fun free(events: List<CalendarAsk.Event>, from: Long, until: Long, minutes: Int): List<Pair<Long, Long>> {
        val out = mutableListOf<Pair<Long, Long>>()
        var cursor = from
        for (e in overlapping(events, from, until)) {
            if (e.start - cursor >= minutes * 60_000L) out += cursor to e.start
            cursor = maxOf(cursor, e.end)
        }
        if (until - cursor >= minutes * 60_000L) out += cursor to until
        return out
    }

    const val DAY_STARTS = 8
    const val DAY_ENDS = 20

    /** The hours looked at for free time: 8 am to 8 pm, and never before the next quarter hour from now. */
    fun window(day: LocalDate, now: LocalDateTime, zone: ZoneId): Pair<Long, Long>? {
        var start = day.atTime(DAY_STARTS, 0)
        if (day == now.toLocalDate() && now.isAfter(start)) {
            val m = now.minute
            start = now.withSecond(0).withNano(0).plusMinutes(((15 - m % 15) % 15).toLong())
        }
        val end = day.atTime(DAY_ENDS, 0)
        if (!start.isBefore(end)) return null
        return start.atZone(zone).toInstant().toEpochMilli() to end.atZone(zone).toInstant().toEpochMilli()
    }

    // ── Saying it ───────────────────────────────────────────────────────────────────────
    private fun clock(ms: Long, zone: ZoneId): String = WhenParser.clock(Instant.ofEpochMilli(ms).atZone(zone).toLocalTime())
    private fun span(e: CalendarAsk.Event, zone: ZoneId) = "${e.title} (${clock(e.start, zone)} to ${clock(e.end, zone)})"
    private fun dayName(day: LocalDate, today: LocalDate): String = when (day) {
        today -> "today"
        today.plusDays(1) -> "tomorrow"
        else -> "on " + day.dayOfWeek.name.lowercase(Locale.ROOT).replaceFirstChar { it.titlecase(Locale.ROOT) } + " " + day.dayOfMonth + " " +
            day.month.name.lowercase(Locale.ROOT).replaceFirstChar { it.titlecase(Locale.ROOT) }.take(3)
    }
    private fun length(minutes: Int): String = when {
        minutes == 60 -> "1 hour"
        minutes % 60 == 0 -> "${minutes / 60} hours"
        minutes > 60 -> "${minutes / 60} h ${minutes % 60} min"
        else -> "$minutes minutes"
    }

    private fun allDayNote(events: List<CalendarAsk.Event>): String =
        events.filter { it.allDay }.map { it.title }.distinct().let { if (it.isEmpty()) "" else " All-day in your calendar: " + it.joinToString(", ") + "." }
    private fun more(total: Int, shown: Int) = if (total > shown) " …and ${total - shown} more." else ""

    /** [day] are all the events read for that day; all-day entries are named, not counted as busy. */
    fun sayFreeAt(ask: Ask.FreeAt, day: List<CalendarAsk.Event>, start: Long, end: Long, now: LocalDateTime, zone: ZoneId): String {
        val busy = overlapping(day, start, end)
        val whenText = "${dayName(ask.at.toLocalDate(), now.toLocalDate())} at ${WhenParser.clock(ask.at.toLocalTime())}"
        return (if (busy.isEmpty()) "You're free $whenText for ${length(ask.minutes)}: nothing timed in your calendar then."
        else "You're busy $whenText: " + busy.joinToString("; ") { span(it, zone) } + ".") + allDayNote(day)
    }

    fun sayFree(ask: Ask.FreeSlots, day: List<CalendarAsk.Event>, window: Pair<Long, Long>?, now: LocalDateTime, zone: ZoneId): String {
        val name = dayName(ask.day, now.toLocalDate())
        if (window == null) return "It is past 8 pm, and I only look for free time between 8 am and 8 pm."
        val gaps = free(day, window.first, window.second, ask.minutes)
        val hours = "between ${clock(window.first, zone)} and ${clock(window.second, zone)}"
        return (if (gaps.isEmpty()) "No free gap of ${length(ask.minutes)} $name $hours."
        else "Free $name, $hours: " + gaps.take(6).joinToString("; ") { "${clock(it.first, zone)} to ${clock(it.second, zone)}" } + "." + more(gaps.size, 6)) + allDayNote(day)
    }

    fun sayClashes(ask: Ask.Clashes, pairs: List<Pair<CalendarAsk.Event, CalendarAsk.Event>>, today: LocalDate, zone: ZoneId): String {
        val span = if (ask.days == 1) dayName(ask.from, today) else if (ask.from == today) "in the next ${ask.days} days" else "next week"
        if (pairs.isEmpty()) return "No clashes $span."
        fun day(ms: Long) = dayName(Instant.ofEpochMilli(ms).atZone(zone).toLocalDate(), today)
        val head = if (pairs.size == 1) "1 clash $span:" else "${pairs.size} clashes $span:"
        return head + "\n" + pairs.take(8).joinToString("\n") { (a, b) -> "${day(a.start).replaceFirstChar { it.titlecase(Locale.ROOT) }}: ${span(a, zone)} overlaps ${span(b, zone)}." } + more(pairs.size, 8)
    }

    /**
     * What is said once the Calendar app has been asked for a new event. UnoOne cannot see what
     * that app then shows, so it says what it asked for, not that the event exists.
     */
    fun sayAdded(ask: Ask.Add, day: List<CalendarAsk.Event>?, start: Long, end: Long, now: LocalDateTime, zone: ZoneId): String {
        val base = "I've asked your Calendar app for a new event: \"${ask.title}\", ${WhenParser.say(ask.at, now)}, ${length(ask.minutes)}. " +
            "It should be on screen now. Check it and press save: nothing is saved until you do."
        val guessed = if (ask.assumed.isEmpty()) "" else " I took " + ask.assumed.joinToString(" and ") + "."
        val busy = day?.let { overlapping(it, start, end) }
        val warn = when {
            busy == null -> " I could not check it against your calendar."
            busy.isEmpty() -> ""
            else -> " Heads-up: it overlaps " + busy.joinToString("; ") { span(it, zone) } + "."
        }
        return base + guessed + warn + (day?.let(::allDayNote) ?: "")
    }
}
