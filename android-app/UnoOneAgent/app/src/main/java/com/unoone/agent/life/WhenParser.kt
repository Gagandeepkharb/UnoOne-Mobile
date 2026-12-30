package com.unoone.agent.life

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale

/**
 * Reads WHEN from a plain sentence — "tomorrow at 5", "in half an hour", "kal subah 8 baje",
 * "every Monday at 9", "a week before 12 March" — by fixed rules, never by a language model, so
 * a time is either read exactly or not read at all.
 *
 * When any part of the time is left unread, the result is marked [Result.unclear] and nothing is saved:
 * the owner is asked instead. Refusing is always preferred to guessing.
 *
 * Whatever had to be assumed (5 → 5 PM, "morning" → 8 AM, no time → 9 AM) is listed in
 * [Result.assumed] and is always said back to the owner. Plain logic: no Android, no clock of its own.
 */
object WhenParser {
    enum class Repeat { NONE, DAILY, WEEKDAYS, WEEKLY, MONTHLY }

    data class Result(
        val at: LocalDateTime,
        val repeat: Repeat,
        /** What was not said and had to be chosen, in the owner's words. Empty when everything was stated. */
        val assumed: List<String>,
        /** The sentence with the time words taken out — what the reminder is about. */
        val rest: String,
        /** A day and time were stated and they are already behind us. Never moved silently. */
        val past: Boolean = false,
        /** Something about the time was left unread ("fri", "except Sunday", "10 minutes before", a second time). Nothing may be saved from it. */
        val unclear: Boolean = false,
    )

    const val MORNING = 8; const val AFTERNOON = 15; const val EVENING = 18; const val NIGHT = 21; const val NO_TIME = 9

    private fun rx(p: String) = Regex(p, RegexOption.IGNORE_CASE)
    private val numberWords = mapOf(
        "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10,
        "eleven" to 11, "twelve" to 12, "fifteen" to 15, "twenty" to 20, "thirty" to 30, "forty" to 40, "forty-five" to 45, "fifty" to 50,
        "a" to 1, "an" to 1, "ek" to 1, "do" to 2, "teen" to 3, "char" to 4, "chaar" to 4, "paanch" to 5, "panch" to 5, "chhe" to 6, "che" to 6,
        "chah" to 6, "saat" to 7, "aath" to 8, "nau" to 9, "das" to 10, "gyarah" to 11, "barah" to 12, "pandrah" to 15, "bees" to 20, "tees" to 30,
        "एक" to 1, "दो" to 2, "तीन" to 3, "चार" to 4, "पांच" to 5, "पाँच" to 5, "छह" to 6, "छः" to 6, "सात" to 7, "आठ" to 8, "नौ" to 9, "दस" to 10, "ग्यारह" to 11, "बारह" to 12,
    )
    private const val NUM = "(\\d{1,3}|[a-z\\u0900-\\u097F]+(?:-five)?)"
    private fun number(s: String): Int? = s.toIntOrNull() ?: numberWords[s.lowercase(Locale.ROOT)]

    private val weekdays = mapOf("monday" to DayOfWeek.MONDAY, "tuesday" to DayOfWeek.TUESDAY, "wednesday" to DayOfWeek.WEDNESDAY, "thursday" to DayOfWeek.THURSDAY,
        "friday" to DayOfWeek.FRIDAY, "saturday" to DayOfWeek.SATURDAY, "sunday" to DayOfWeek.SUNDAY,
        "mon" to DayOfWeek.MONDAY, "tue" to DayOfWeek.TUESDAY, "tues" to DayOfWeek.TUESDAY, "wed" to DayOfWeek.WEDNESDAY, "thu" to DayOfWeek.THURSDAY, "thurs" to DayOfWeek.THURSDAY,
        "fri" to DayOfWeek.FRIDAY, "sat" to DayOfWeek.SATURDAY, "sun" to DayOfWeek.SUNDAY,
        "somvar" to DayOfWeek.MONDAY, "mangalvar" to DayOfWeek.TUESDAY, "budhvar" to DayOfWeek.WEDNESDAY, "guruvar" to DayOfWeek.THURSDAY,
        "shukravar" to DayOfWeek.FRIDAY, "shanivar" to DayOfWeek.SATURDAY, "ravivar" to DayOfWeek.SUNDAY, "itvar" to DayOfWeek.SUNDAY)
    private const val DAY = "(monday|tuesday|wednesday|thursday|friday|saturday|sunday|mon|tues?|wed|thu(?:rs)?|fri|sat|sun|somvar|mangalvar|budhvar|guruvar|shukravar|shanivar|ravivar|itvar)"

    // ---- repeats
    private val everyWeekday = rx("\\b(?:every|each|har)\\s+(?:week\\s*day|working\\s+day)s?\\b|\\bon\\s+weekdays\\b|\\bweekdays\\b")
    /** "daily / weekly / monthly" are a repeat only where they cannot be describing a thing ("the weekly report", "daily news"). */
    private const val AS_REPEAT = "(?=\\s*(?:$|[,.;]|(?:at|on|by|in|around|from|ko)\\b|\\d|morning|evening|night|subah|shaam|raat))"
    private val everyDay = rx("\\b(?:every\\s*day|each\\s+day|every\\s+(?:morning|evening|night)|roz(?:ana)?|har\\s+(?:din|roz))\\b|\\bdaily\\b$AS_REPEAT|^daily\\b|हर\\s+(?:दिन|रोज़?)|रोज़?")
    private val everyNamedDay = rx("\\b(?:every|each|har)\\s+$DAY\\b")
    private val everyWeek = rx("\\b(?:every\\s+week|har\\s+hafte)\\b|\\bweekly\\b$AS_REPEAT|^weekly\\b")
    private val everyMonth = rx("\\b(?:every\\s+month|each\\s+month|har\\s+mahine)\\b|\\bmonthly\\b$AS_REPEAT|^monthly\\b|हर\\s+महीने")
    private val unsupportedRepeat = rx("\\b(?:every|each)\\s+(?:other|second|alternate|\\d+|two|three|four|few|year|hour|minute|quarter)\\b|\\b(?:yearly|annually|hourly|fortnightly)\\b")

    // ---- from now
    private const val UNIT = "(min(?:ute)?s?|mins?|hours?|hrs?|ghante|ghanta|days?|din|weeks?|hafte|hafta|months?|mahine|mahina|मिनट|घंटे|घंटा|दिन)"
    private val inDuration = rx("\\b(?:in|after)\\s+(?:about\\s+)?$NUM\\s*(?:and\\s+a\\s+half\\s+)?$UNIT\\b(?:\\s+and\\s+a\\s+half\\b)?(?:\\s+(?:from\\s+now|time))?")
    private val durationBaad = rx("(?<![\\w\\u0900-\\u097F])$NUM\\s*$UNIT\\s+(?:baad|mein|me|बाद|में)(?![\\w\\u0900-\\u097F])")
    private val halfHour = rx("\\b(?:in|after)\\s+(?:half\\s+an?\\s+hour|30\\s*min(?:ute)?s?)\\b|\\baadhe?\\s+ghante\\s+(?:baad|mein|me)\\b|आधे\\s+घंटे\\s+(?:बाद|में)")
    private val hourAndHalf = rx("\\b(?:in|after)\\s+(?:an?\\s+hour\\s+and\\s+a\\s+half|one\\s+and\\s+a\\s+half\\s+hours?)\\b|\\bdedh\\s+ghante\\s+(?:baad|mein|me)\\b")
    private val quarterHour = rx("\\b(?:in|after)\\s+(?:a\\s+)?quarter\\s+of\\s+an\\s+hour\\b")

    // ---- lead: "a week before <date>"
    private val before = rx("\\b(?:(the)\\s+day|$NUM\\s+(days?|weeks?|months?))\\s+(?:before|prior\\s+to|ahead\\s+of)\\b")

    // ---- days
    private val dayAfterTomorrow = rx("\\b(?:the\\s+)?day\\s+after\\s+tomorrow\\b|\\bparso(?:n)?\\b|परसों")
    private val tomorrow = rx("\\b(?:tomorrow|tmrw|tmr|tomm?orow|kal)\\b|कल")
    private val today = rx("\\b(?:today|aaj)\\b|आज")
    private val tonight = rx("\\b(?:tonight|aaj\\s+raat)\\b|आज\\s+रात")
    private val weekend = rx("\\b(?:this|the|on\\s+the|over\\s+the)\\s+weekend\\b")
    private val nextWeek = rx("\\bnext\\s+week\\b|\\bagle\\s+hafte\\b")
    private val nextMonth = rx("\\bnext\\s+month\\b|\\bagle\\s+mahine\\b")
    private val monthEnd = rx("\\b(?:at\\s+|by\\s+|on\\s+)?(?:the\\s+)?(?:end\\s+of\\s+(?:the\\s+|this\\s+)?month|month\\s*-?\\s*end)\\b")
    private val ordinalDay = rx("\\b(?:on\\s+)?(?:the\\s+)?(\\d{1,2})(?:st|nd|rd|th)\\b(?!\\s*(?:floor|time|place|grade|class|std|standard|anniversary|birthday))|(?<![\\d:./-])(\\d{1,2})\\s+(?:tarikh|taarikh)\\b")
    private val joiner = rx("(?:\\b(?:on|this|next|coming|by|till|until|upto|before|for|ko|se\\s+pehle|tak)\\s+)$")
    private val trailingJoiner = rx("^\\s*(?:ko|tak|se\\s+pehle|पर|को|तक)(?![\\w\\u0900-\\u097F])")

    // ---- clock
    private const val MERIDIEM = "(a\\.?m\\.?|p\\.?m\\.?)"
    private val clockColon = rx("(?<![\\d.:/-])(\\d{1,2}):(\\d{2})(?![\\d:./-])\\s*$MERIDIEM?(?![a-z])")
    /** "5.30" is a time only with am/pm or after "at/by" — otherwise it is a price or a version. */
    private val clockDot = rx("(?<![\\d.:/-])(\\d{1,2})\\.(\\d{2})(?![\\d:./-])\\s*$MERIDIEM(?![a-z])|\\b(?:at|by|around)\\s+(\\d{1,2})\\.(\\d{2})(?![\\d:./-])(?!\\s*$NOT_AN_HOUR)(?:\\s*$MERIDIEM(?![a-z]))?")
    private val hourMeridiem = rx("(?<![\\d.:/-])(\\d{1,2})\\s*$MERIDIEM(?![a-z])")
    private val fraction = rx("\\b(saade|sadhe|sawa|savaa|paune|pone)\\s+$NUM(?:\\s*(?:baje|बजे))?(?![\\w\\u0900-\\u097F])|(साढ़े|साढे|सवा|पौने)\\s*$NUM(?:\\s*बजे)?")
    private val dedh = rx("\\b(dedh|dhai)\\s*(?:baje|बजे)\\b")
    private val halfPast = rx("\\b(half|quarter)\\s+(past|to)\\s+$NUM\\b")
    private val baje = rx("(?<![\\w\\u0900-\\u097F.:])$NUM\\s*(?:o'?\\s*clock|baje|बजे)(?![\\w\\u0900-\\u097F])")
    /** After a number, these mean it is a count, a place or a thing — not an hour. */
    private const val NOT_AN_HOUR = "(?:min|hours?\\b|hrs?\\b|days?\\b|weeks?\\b|months?\\b|years?\\b|%|percent|rs\\b|inr|rupees?|st\\b|nd\\b|rd\\b|th\\b|people|persons?|guys|pax|k\\b|km|kg|g\\b|ml|l\\b|lakh|crore|times|x\\b|" +
        "stars?\\b|downing|street|road|lane|avenue|block|sector|phase|gate|platform|terminal|floor|bhk|seater|tablets?|pills?|capsules?|drops|spoons?|cups?|glasses|pieces?|pcs|packets?|copies|pages?|items?|bottles?|boxes|rounds?|sets?|reps?|kms?)"
    private val atHour = rx("\\b(?:at|by|around|@)\\s+(\\d{1,2})(?:\\s+([0-5]\\d))?(?![\\d:.]|\\s*$NOT_AN_HOUR|\\s*(?:am|pm)\\b)")
    private val atFourDigits = rx("\\b(?:at|by|around|@)\\s+([01]\\d|2[0-3])([0-5]\\d)(?:\\s*(?:hrs?|hours))?(?![\\d:.])")
    private val minutesToHour = rx("\\b(?:at|by|around)\\s+(\\d{1,2})\\s+(to|past)\\s+(\\d{1,2})(?![\\d:.]|\\s*$NOT_AN_HOUR)")
    /** A bare number right at the end ("tomorrow 7", "kal 9 30"): read only when nothing follows it. */
    private val trailingHour = rx("^\\s*(\\d{1,2})(?:[\\s:.]([0-5]\\d))?\\s*$")
    private val idiom = rx("\\baaj\\s*kal\\b|आज\\s*कल")
    private val pastTense = rx("\\b(?:tha|thi|the\\s+na|gaya|gayi|gaye|kiya|hua|hui|aaya|aayi)\\b|था|थी|गया|गई")
    private const val SHORT_DAY = "(?:mon|tues?|wed|thu(?:rs?)?|fri|sat|sun)"
    private const val MONTH = "(?:jan|feb|mar|apr|may|jun|jul|aug|sept?|oct|nov|dec)[a-z]*"
    /** Time words that were NOT read. Any of these left in the title means the time is not fully understood. */
    private val unread = rx(
        "\\b(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday)s?\\b|\\b(?:somvar|mangalvar|budhvar|guruvar|shukravar|shanivar|ravivar|itvar)\\b|" +
        "\\b(?:on|this|next|every|by|till|until|last)\\s+$SHORT_DAY\\b|\\b$SHORT_DAY\\s+(?:at\\b|\\d|morning|evening|night)|^$SHORT_DAY\\b|" +
        "\\b\\d{1,2}(?:st|nd|rd|th)?\\s*(?:of\\s+)?$MONTH\\b|\\b$MONTH\\s+\\d{1,2}\\b|" +
        "\\byesterday\\b|\\blast\\s+(?:night|week|month|year|[a-z]+day)\\b|\\b(?:before|after|until|till|except|from)\\s+(?:\\d|noon|midnight|lunch|dinner|breakfast|$SHORT_DAY|the\\s+\\d)|" +
        "\\band\\s+(?:every|on|$SHORT_DAY)\\b|\\bevery\\s+(?:day|week|month|year|morning|evening|night|other|[a-z]+day|\\d)|\\bexcept\\s+(?:on\\s+)?(?:[a-z]+days?|weekends?)\\b|^end$|^every\\b|\\bevery$|\\b\\d{1,2}\\s*(?:am|pm)\\b|\\b\\d{1,2}[:.]\\d{2}\\b|\\b(?:at|by)\\s+\\d+\\b(?!\\s*$NOT_AN_HOUR)|" +
        "\\b\\d{1,2}(?:st|nd|rd|th)\\b(?!\\s*(?:floor|time|place|grade|class|std|standard|anniversary|birthday|street|cross|main|block|phase|stage))|" +
        "\\bnext\\s+(?:week|month|year)\\b|\\b(?:month|week)\\s*-?\\s*end\\b|\\bend\\s+of\\s+(?:the\\s+)?(?:month|week|year|next)\\b|\\b\\d+\\s*(?:min(?:ute)?s?|hours?|hrs?)\\s+(?:before|after|early|earlier|prior)\\b|" +
        "\\b(?:an?|one|half\\s+an)\\s+hour\\s+(?:before|after|early|earlier|prior)\\b|\\bbaje\\b|बजे")
    private val noon = rx("\\b(?:at\\s+)?(?:noon|midday|12\\s+noon)\\b")
    private val midnight = rx("\\b(?:at\\s+)?midnight\\b")
    private val morning = rx("\\b(?:in\\s+the\\s+|this\\s+|early\\s+)?(?:morning|subah|savere)\\b(?:\\s+(?:ko|mein|me))?|सुबह")
    private val afternoon = rx("\\b(?:in\\s+the\\s+|this\\s+)?(?:afternoon|dopahar)\\b(?:\\s+(?:ko|mein|me))?|दोपहर")
    private val evening = rx("\\b(?:in\\s+the\\s+|this\\s+)?(?:evening|shaam|sham)\\b(?:\\s+(?:ko|mein|me))?|शाम")
    private val night = rx("\\b(?:at\\s+|in\\s+the\\s+)?(?:night|raat)\\b(?:\\s+(?:ko|mein|me))?|रात")
    private val firstThing = rx("\\bfirst\\s+thing\\b")

    private class Scan(original: String) {
        val text = original
        val work = StringBuilder(original)
        val cut = mutableListOf<IntRange>()
        /** Finds, records the span to remove from the title, and blanks it so nothing reads it twice. */
        fun take(r: Regex, extendLeft: Boolean = false): MatchResult? {
            val m = r.find(work.toString()) ?: return null
            var start = m.range.first
            if (extendLeft) joiner.find(work.substring(0, start))?.let { start = it.range.first }
            var end = m.range.last
            trailingJoiner.find(work.substring(end + 1))?.let { end += it.range.last + 1 }
            blank(start..end)
            return m
        }
        fun blank(range: IntRange) { cut += range; for (i in range) work.setCharAt(i, ' ') }
        /** True when [range] touches something already read, or stands at the very start or end of the sentence. */
        fun touches(range: IntRange): Boolean {
            var i = range.first - 1; while (i >= 0 && text[i] == ' ') i--
            var j = range.last + 1; while (j < text.length && text[j] == ' ') j++
            return i < 0 || j >= text.length || cut.any { i in it } || cut.any { j in it }
        }
        /** Like [take], but only when [ok] accepts the match. */
        fun takeIf(r: Regex, ok: (MatchResult) -> Boolean): MatchResult? {
            val m = r.find(work.toString()) ?: return null
            if (!ok(m)) return null
            blank(m.range); return m
        }
        /** What stands directly after the last thing read, up to the end. */
        fun afterLastCut(): Pair<Int, String>? = cut.maxByOrNull { it.last }?.let { (it.last + 1) to work.substring(it.last + 1) }
        fun rest(): String {
            val keep = StringBuilder()
            for (i in text.indices) if (cut.none { i in it }) keep.append(text[i]) else if (keep.isNotEmpty() && keep.last() != ' ') keep.append(' ')
            return tidy(keep.toString())
        }
    }

    private val leadWords = rx("^(?:[\\s,;:.\\-–—]|\\b(?:to|that|about|for|and|at|on|by|in|ki|ke\\s+liye|please)\\b(?=\\s|$))+")
    private val tailWords = rx("(?:[\\s,;:.\\-–—]|(?<=\\s|^)(?:at|on|by|in|and|to|for|around|from|ko|pe|par|ki|the)\\b)+$")
    private fun tidy(s: String): String {
        var t = s.replace(Regex("\\s+"), " ").trim()
        repeat(3) { t = tailWords.replace(leadWords.replace(t, ""), "").trim() }
        return t.replace(Regex("\\s+([,.;:!?])"), "$1").trim()
    }

    /** A repeat this cannot keep ("every other day", "yearly"), in the owner's words — or null. */
    fun unsupportedRepeat(sentence: String): String? = unsupportedRepeat.find(sentence)?.value

    /** Null when the sentence says nothing about when. */
    fun parse(sentence: String, now: LocalDateTime): Result? {
        if (sentence.isBlank() || sentence.length > 600 || sentence.lowercase(Locale.ROOT).length != sentence.length) return null
        val s = Scan(sentence)
        val assumed = mutableListOf<String>()
        val nowMinute = now.withSecond(0).withNano(0)
        val base = now.toLocalDate()
        var unclear = false
        fun done(at: LocalDateTime, repeat: Repeat, past: Boolean = false): Result {
            val rest = s.rest()
            val leftover = unread.containsMatchIn(rest.lowercase(Locale.ROOT))
            // Whatever was read, a result at or behind this moment is never offered as a time to ring.
            return Result(at, repeat, assumed, rest, past = past || !at.isAfter(now), unclear = unclear || leftover)
        }

        // "aaj kal" means "these days"; "kal … gaya tha" is yesterday — neither is a day to ring on.
        idiom.find(s.work.toString())?.let { s.work.replace(it.range.first, it.range.last + 1, " ".repeat(it.value.length)) }
        if (tomorrow.containsMatchIn(s.work.toString()) && pastTense.containsMatchIn(s.work.toString())) unclear = true

        // 1. Repeats.
        if (unsupportedRepeat.containsMatchIn(s.work.toString())) return null
        var repeat = Repeat.NONE
        var repeatDay: DayOfWeek? = null
        val named = if (everyWeekday.containsMatchIn(s.work.toString())) null else s.take(everyNamedDay)
        if (named != null) { repeat = Repeat.WEEKLY; repeatDay = weekdays[named.groupValues[1].lowercase(Locale.ROOT)] }
        else if (s.take(everyWeekday) != null) repeat = Repeat.WEEKDAYS
        else if (everyDay.containsMatchIn(s.work.toString())) {
            // "every morning" keeps its day part for the clock below.
            val m = everyDay.find(s.work.toString())!!
            if (rx("^every\\s+(?:morning|evening|night)$").matches(m.value)) s.blank(m.range.first until m.range.first + 5) else s.take(everyDay)
            repeat = Repeat.DAILY
        } else if (s.take(everyWeek) != null) repeat = Repeat.WEEKLY
        else if (s.take(everyMonth) != null) repeat = Repeat.MONTHLY

        // 2. A span from now. Minutes and hours are exact by themselves; days, weeks and months give the day.
        var spanGivesDay = false
        val fromNow: LocalDateTime? = run {
            val exact = now.withNano(0)
            if (s.take(hourAndHalf) != null) return@run exact.plusMinutes(90)
            if (s.take(halfHour) != null) return@run exact.plusMinutes(30)
            if (s.take(quarterHour) != null) return@run exact.plusMinutes(15)
            for (r in listOf(inDuration, durationBaad)) {
                val m = r.find(s.work.toString()) ?: continue
                val n = number(m.groupValues[1]) ?: continue
                if (n !in 1..999) continue
                val half = m.value.contains("and a half", true)
                val unit = m.groupValues[2].lowercase(Locale.ROOT)
                s.take(r)
                return@run when {
                    unit.startsWith("min") || unit == "मिनट" -> exact.plusMinutes(n.toLong()).plusSeconds(if (half) 30 else 0)
                    unit.startsWith("h") && !unit.startsWith("haf") || unit.startsWith("ghant") || unit.startsWith("घंट") -> exact.plusMinutes(n * 60L + if (half) 30 else 0)
                    else -> {
                        spanGivesDay = true
                        if (half) unclear = true
                        if (unit.startsWith("d") || unit == "दिन") exact.plusDays(n.toLong()) else if (unit.startsWith("w") || unit.startsWith("haf")) exact.plusWeeks(n.toLong()) else exact.plusMonths(n.toLong())
                    }
                }
            }
            null
        }

        // 3. "a week before …"
        var lead: ((LocalDate) -> LocalDate)? = null
        s.take(before)?.let { m ->
            val n = if (m.groupValues[1].isNotEmpty()) 1 else number(m.groupValues[2]) ?: 1
            val unit = m.groupValues[3].lowercase(Locale.ROOT)
            lead = { d -> if (unit.startsWith("week")) d.minusWeeks(n.toLong()) else if (unit.startsWith("month")) d.minusMonths(n.toLong()) else d.minusDays(n.toLong()) }
        }

        // 4. The day.
        var date: LocalDate? = null
        var isTonight = false
        var weekdayNamed = false
        var saidThis = false
        when {
            spanGivesDay -> date = fromNow!!.toLocalDate()
            s.take(tonight) != null -> { date = base; isTonight = true }
            s.take(dayAfterTomorrow, extendLeft = true) != null -> date = base.plusDays(2)
            s.take(tomorrow, extendLeft = true) != null -> date = base.plusDays(1)
            s.take(today, extendLeft = true) != null -> date = base
            // On a Sunday, "this weekend" is today.
            s.take(weekend) != null -> date = if (base.dayOfWeek == DayOfWeek.SUNDAY) base else base.with(TemporalAdjusters.nextOrSame(DayOfWeek.SATURDAY))
            s.take(monthEnd) != null -> date = base.with(TemporalAdjusters.lastDayOfMonth())
            s.take(nextWeek) != null -> { date = base.with(TemporalAdjusters.next(DayOfWeek.MONDAY)); assumed += "next week → ${day(date!!, base)}" }
            s.take(nextMonth) != null -> { date = base.plusMonths(1).withDayOfMonth(1); assumed += "next month → ${day(date!!, base)}" }
            else -> {
                val found = LifeDates.findAll(s.work.toString(), base, forward = true).firstOrNull()
                if (found != null) {
                    date = found.date
                    weekdayNamed = found.phrase.lowercase(Locale.ROOT) in weekdays
                    var start = found.start
                    val before = s.work.substring(0, start)
                    val wasNext = Regex("(?i)\\bnext\\s+$").containsMatchIn(before)
                    saidThis = Regex("(?i)\\bthis\\s+$").containsMatchIn(before)
                    joiner.find(before)?.let { start = it.range.first }
                    var end = found.start + found.phrase.length - 1
                    trailingJoiner.find(s.work.substring(end + 1))?.let { end += it.range.last + 1 }
                    s.blank(start..end)
                    if (weekdayNamed && wasNext) assumed += "next ${found.phrase} → ${day(found.date, base)}"
                    // "every Saturday and Sunday", "every day except Sunday": a second day cannot be kept, so nothing is.
                    // "weekly on Monday" names the one day it repeats on, which is fine.
                    if (weekdayNamed && repeat != Repeat.NONE && !(repeat == Repeat.WEEKLY && repeatDay == null)) unclear = true
                } else s.take(ordinalDay)?.let { m ->
                    val d = (m.groupValues[1].ifEmpty { m.groupValues[2] }).toInt()
                    if (d in 1..31) date = (0..2L).map { base.plusMonths(it) }.firstNotNullOfOrNull { mo ->
                        runCatching { mo.withDayOfMonth(d) }.getOrNull()?.takeIf { !it.isBefore(base) } }
                }
            }
        }
        if (repeatDay != null && date == null) date = base.with(TemporalAdjusters.nextOrSame(repeatDay))
        lead?.let { l -> date = date?.let(l) ?: return null } // "a week before" needs a day to count from

        // 5. The clock.
        var part: Int? = null // default hour of a named part of the day
        var pm: Boolean? = null
        var partName = ""
        fun setPart(hour: Int, isPm: Boolean, name: String) { part = hour; pm = isPm; partName = name }
        if (isTonight) setPart(NIGHT, true, "tonight")
        var time: LocalTime? = null
        var bare = false
        fun meridiem(h: Int, token: String): Int? {
            if (h !in 1..12) return null
            val isPm = token.startsWith("p", true)
            return if (isPm) (if (h == 12) 12 else h + 12) else (if (h == 12) 0 else h)
        }
        fun bareTime(h: Int, mi: Int): Boolean {
            if (h > 23 || mi > 59) return false
            if (h == 0 || h > 12) time = LocalTime.of(h, mi) else { time = LocalTime.of(h % 12, mi); bare = true }
            return true
        }
        run {
            for (r in listOf(clockColon, clockDot)) {
                val m = s.take(r) ?: continue
                val g = m.groupValues
                val h = (g[1].ifEmpty { g[4] }).toInt(); val mi = (g[2].ifEmpty { g[5] }).toInt()
                if (mi > 59) return null
                // "at 8.30 pm": the am/pm after a dotted time that follows "at" is read too (it was dropped, giving 8:30 AM).
                val half = g[3].ifEmpty { g.getOrElse(6) { "" } }
                if (half.isNotEmpty()) { time = LocalTime.of(meridiem(h, half) ?: return null, mi); return@run }
                if (!bareTime(h, mi)) return null
                return@run
            }
            s.take(hourMeridiem)?.let { m -> time = LocalTime.of(meridiem(m.groupValues[1].toInt(), m.groupValues[2]) ?: return null, 0); return@run }
            s.take(fraction)?.let { m ->
                val word = (m.groupValues[1].ifEmpty { m.groupValues[3] }).lowercase(Locale.ROOT)
                val h = number(m.groupValues[2].ifEmpty { m.groupValues[4] }) ?: return null
                if (h !in 1..12) return null
                time = when (word) {
                    "saade", "sadhe", "साढ़े", "साढे" -> LocalTime.of(h % 12, 30)
                    "sawa", "savaa", "सवा" -> LocalTime.of(h % 12, 15)
                    else -> LocalTime.of((h + 11) % 12, 45)
                }
                bare = true; return@run
            }
            s.take(dedh)?.let { m -> time = if (m.groupValues[1].equals("dedh", true)) LocalTime.of(1, 30) else LocalTime.of(2, 30); bare = true; return@run }
            s.take(halfPast)?.let { m ->
                val h = number(m.groupValues[3]) ?: return null
                if (h !in 1..12) return null
                val minutes = if (m.groupValues[1].equals("half", true)) 30 else 15
                time = if (m.groupValues[2].equals("past", true)) LocalTime.of(h % 12, minutes) else LocalTime.of((h + 11) % 12, 60 - minutes)
                bare = true; return@run
            }
            if (s.take(noon) != null) { time = LocalTime.NOON; return@run }
            if (s.take(midnight) != null) { time = LocalTime.MIDNIGHT; date = (date ?: base).plusDays(1); return@run }
            s.take(atFourDigits)?.let { m -> time = LocalTime.of(m.groupValues[1].toInt(), m.groupValues[2].toInt()); return@run }
            s.take(minutesToHour)?.let { m ->
                // "at 10 to 5" is 4:50; "at 10 past 5" is 5:10.
                val mins = m.groupValues[1].toInt(); val h = m.groupValues[3].toInt()
                if (mins !in 1..59 || h !in 1..12) return null
                time = if (m.groupValues[2].equals("past", true)) LocalTime.of(h % 12, mins) else LocalTime.of((h + 11) % 12, 60 - mins)
                bare = true; return@run
            }
            baje.find(s.work.toString())?.let { m ->
                val h = number(m.groupValues[1])
                if (h != null && h <= 23) { s.take(baje); bareTime(h, 0); return@run }
            }
            s.take(atHour)?.let { m -> if (!bareTime(m.groupValues[1].toInt(), m.groupValues[2].toIntOrNull() ?: 0)) return null; return@run }
        }
        // A part of the day counts only where it is clearly about the time: with "in the / this / at", next to
        // something already read, or at the very start or end — never from the middle of what to remember ("morning tea").
        fun partWord(r: Regex): Boolean = s.takeIf(r) { m -> m.value.trim().contains(' ') || s.touches(m.range) } != null
        if (partWord(morning)) setPart(MORNING, false, "morning")
        else if (partWord(afternoon)) setPart(AFTERNOON, true, "afternoon")
        else if (partWord(evening)) setPart(EVENING, true, "evening")
        else if (!isTonight && partWord(night)) setPart(NIGHT, true, "night")
        if (s.take(firstThing) != null && part == null) setPart(MORNING, false, "first thing")
        // A bare number that ends the sentence right after the day ("tomorrow 7", "kal 9 30") is the hour.
        // The same number followed by more words is not guessed at: it stays, and marks the time as unclear.
        if (time == null && (date != null || part != null)) s.afterLastCut()?.let { (from, tail) ->
            val m = trailingHour.find(tail)
            if (m != null && bareTime(m.groupValues[1].toInt(), m.groupValues[2].toIntOrNull() ?: 0)) s.blank(from until from + tail.length)
            else if (Regex("^\\s*\\d{1,4}(?!\\d)(?!\\s*$NOT_AN_HOUR)", RegexOption.IGNORE_CASE).containsMatchIn(tail)) unclear = true
        }

        if (fromNow != null && !spanGivesDay) {
            // "in 10 minutes" together with a clock time, a day or a repeat cannot both be meant.
            if (time != null || part != null || date != null || repeat != Repeat.NONE || lead != null) unclear = true
            return done(fromNow, Repeat.NONE)
        }
        if (spanGivesDay && time == null && part == null) return done(fromNow!!, Repeat.NONE).let { if (repeat != Repeat.NONE) it.copy(unclear = true) else it }
        if (date == null && time == null && part == null && repeat == Repeat.NONE) return null

        // 6. Put the clock on the day.
        val nightWord = partName == "night" || partName == "tonight"
        val clockTime: LocalTime = when {
            time != null && !bare -> time!!
            time != null && pm != null -> {
                val t = time!!
                when {
                    // Midnight and the small hours of a night belong to the calendar day after that evening —
                    // unless it is already past midnight and "tonight" is the night we are in.
                    nightWord && (t.hour == 0 || t.hour in 1..4) -> {
                        val alreadyThatNight = (date == null || date == base) && now.hour < 5
                        if (!alreadyThatNight) date = (date ?: base).plusDays(1)
                        assumed += "${if (t.hour == 0) 12 else t.hour} at night → ${clock(t)}, ${day(date ?: base, base)}"
                        t
                    }
                    t.hour == 0 -> t.withHour(12)                       // "12 in the morning / afternoon" is noon
                    pm == true -> t.plusHours(12)
                    else -> t
                }
            }
            time != null -> {
                // A bare "5": the first of 5 AM / 5 PM still ahead today; on another day, the waking-hours reading.
                val t = time!!
                val am = if (t.hour == 0) t.withHour(12) else t
                val pmTime = if (t.hour == 0) t.withHour(12) else t.plusHours(12)
                val waking = if (t.hour == 0 || t.hour in 1..6) pmTime else am
                val chosen = if (date == null || date == base) listOf(am, pmTime).distinct().firstOrNull { it.isAfter(now.toLocalTime()) && it.hour >= 5 } ?: waking else waking
                assumed += "${t.format(DateTimeFormatter.ofPattern("h:mm", Locale.ENGLISH)).removeSuffix(":00")} → ${clock(chosen)}"
                chosen
            }
            part != null -> { assumed += "$partName → ${clock(LocalTime.of(part!!, 0))}"; LocalTime.of(part!!, 0) }
            date == base && repeat == Repeat.NONE -> {
                // "today", no time: the next round part of the day still ahead.
                val slot = listOf(NO_TIME, 13, EVENING, NIGHT).map { LocalTime.of(it, 0) }.firstOrNull { it.isAfter(now.toLocalTime().plusMinutes(10)) }
                    ?: return done(base.atTime(NIGHT, 0), repeat, past = true)
                assumed += "no time said → ${clock(slot)}"; slot
            }
            else -> { assumed += "no time said → ${clock(LocalTime.of(NO_TIME, 0))}"; LocalTime.of(NO_TIME, 0) }
        }

        var onDay = date ?: base
        var at = onDay.atTime(clockTime)
        if (!at.isAfter(nowMinute)) {
            when {
                // "this Wednesday at 9" said on Wednesday after 9 is behind us, and is said so.
                saidThis || (lead != null) -> return done(at, repeat, past = true)
                // A weekday named today whose time has gone: the same day next week — and that is said back.
                (weekdayNamed && onDay == base) || repeatDay != null || repeat == Repeat.WEEKLY -> {
                    onDay = onDay.plusWeeks(1); at = onDay.atTime(clockTime)
                    if (repeat == Repeat.NONE) assumed += "that time has passed today → ${day(onDay, base)}"
                }
                repeat == Repeat.MONTHLY -> { onDay = onDay.plusMonths(1); at = onDay.atTime(clockTime) }
                date == null || repeat != Repeat.NONE -> {
                    onDay = base.plusDays(1); at = onDay.atTime(clockTime)
                    if (repeat == Repeat.NONE) assumed += "that time has passed today → tomorrow"
                }
                // A stated day and time that are already behind us are never moved silently.
                else -> return done(at, repeat, past = true)
            }
        }
        if (repeat == Repeat.WEEKDAYS) while (at.dayOfWeek == DayOfWeek.SATURDAY || at.dayOfWeek == DayOfWeek.SUNDAY) at = at.plusDays(1)
        return done(at, repeat)
    }

    private val clockFormat = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)
    fun clock(t: LocalTime): String = t.format(clockFormat)

    private fun day(d: LocalDate, today: LocalDate): String = when (d) {
        today -> "today"
        today.plusDays(1) -> "tomorrow"
        else -> d.format(DateTimeFormatter.ofPattern(if (d.year == today.year) "EEE d MMM" else "EEE d MMM yyyy", Locale.ENGLISH))
    }

    /** "today at 5:00 PM", "tomorrow at 9:00 AM", "Fri 27 Nov at 9:00 AM". */
    fun say(at: LocalDateTime, now: LocalDateTime): String = "${day(at.toLocalDate(), now.toLocalDate())} at ${clock(at.toLocalTime())}"

    fun say(repeat: Repeat, at: LocalDateTime): String = when (repeat) {
        Repeat.NONE -> ""
        Repeat.DAILY -> "every day"
        Repeat.WEEKDAYS -> "every weekday"
        Repeat.WEEKLY -> "every ${at.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, Locale.ENGLISH)}"
        Repeat.MONTHLY -> "every month on day ${at.dayOfMonth}"
    }
}
