package com.unoone.agent.life

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

/**
 * Deterministic reader of the dates people and billers actually write in India: 18 Nov,
 * 18 Nov 2026, 18-Nov-26, 18/11/2026, 2026-11-18, Nov 18, 18 नवंबर, today, tomorrow, Friday.
 * Pure, no model, JVM-tested. It never guesses: text with no recognisable date yields null,
 * and ambiguous shapes (a bare "12/11", "18 Nov 10:30", version numbers, "sat", "2 may
 * attend", "Flat 12-3-45") are not read as dates.
 */
object LifeDates {
    private val months = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
    private const val MON = "(jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?|sep(?:t(?:ember)?)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)\\.?(?![a-zA-Z])"
    /** Month names for the "Nov 18" order — "may" is left out there ("I may 5 times"). */
    private const val MON_FIRST = "(jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|june?|july?|aug(?:ust)?|sep(?:t(?:ember)?)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)\\.?"
    private val hindiMonths = mapOf("जनवरी" to 1, "फरवरी" to 2, "फ़रवरी" to 2, "मार्च" to 3, "अप्रैल" to 4, "मई" to 5, "जून" to 6, "जुलाई" to 7,
        "अगस्त" to 8, "सितंबर" to 9, "सितम्बर" to 9, "अक्टूबर" to 10, "अक्तूबर" to 10, "नवंबर" to 11, "नवम्बर" to 11, "दिसंबर" to 12, "दिसम्बर" to 12)

    /** After a date: no more digits or date separators — but a sentence-ending full stop is fine. */
    private const val END = "(?![\\d/\\-])(?!\\.\\d)"
    private val numeric = Regex("(?<![\\d./\\-])(\\d{1,2})([/\\-])(\\d{1,2})\\2((?:19|20)\\d{2}|\\d{2})$END")
    private val dotted = Regex("(?<![\\d./\\-])(\\d{1,2})\\.(\\d{1,2})\\.((?:19|20)\\d{2})$END")
    private val iso = Regex("(?<![\\d./\\-])(\\d{4})-(\\d{1,2})-(\\d{1,2})$END")
    // The year after "18 Nov": 4 digits, or 2 digits only when joined by ' or - ("5 Dec'26", "18-Nov-26") — never "18 Nov 10:30".
    private val dayMonth = Regex("(?<![\\d.:])(\\d{1,2})(?:st|nd|rd|th)?[\\s\\-]*$MON(?:(?:[\\s,\\-]+((?:19|20)\\d{2})|['\\-](\\d{2}))(?![\\d:]))?", RegexOption.IGNORE_CASE)
    private val monthDay = Regex("(?<![a-zA-Z])$MON_FIRST\\s+(\\d{1,2})(?:st|nd|rd|th)?(?![\\d:])(?!\\.\\d)(?!,\\d)(?!(?:st|nd|rd|th)?\\s+week)(?:,?\\s*((?:19|20)\\d{2})(?![\\d:]))?", RegexOption.IGNORE_CASE)
    private val hindiDayMonth = Regex("(?<!\\d)(\\d{1,2})\\s*(${hindiMonths.keys.joinToString("|")})(?:\\s*(\\d{4}))?")
    /** dd/mm with no year — read ONLY right after an explicit due phrase (see [dueDate]). */
    private val dayMonthNoYear = Regex("(?<![\\d./\\-])(\\d{1,2})[/\\-](\\d{1,2})$END")
    private val versionBefore = Regex("(?i)(?:\\bv|\\bver|version|flat|room|score|ip|plot|no\\.?|#)\\s*$")

    private val weekdays = mapOf("monday" to DayOfWeek.MONDAY, "tuesday" to DayOfWeek.TUESDAY, "wednesday" to DayOfWeek.WEDNESDAY,
        "thursday" to DayOfWeek.THURSDAY, "friday" to DayOfWeek.FRIDAY, "saturday" to DayOfWeek.SATURDAY, "sunday" to DayOfWeek.SUNDAY)
    private val word = Regex("[a-zA-Z\u0900-\u097F]+")

    /** A date with where in the text it was found. */
    data class Found(val date: LocalDate, val start: Int, val phrase: String)

    private fun yearless(day: Int, month: Int, anchor: LocalDate, forward: Boolean): LocalDate? {
        val candidates = listOf(anchor.year - 1, anchor.year, anchor.year + 1).mapNotNull { y -> runCatching { LocalDate.of(y, month, day) }.getOrNull() }
        // forward: the next such day on or after the day it was said. Otherwise: the nearest one.
        return if (forward) candidates.firstOrNull { !it.isBefore(anchor) }
        else candidates.minByOrNull { kotlin.math.abs(ChronoUnit.DAYS.between(anchor, it)) }
    }

    private fun make(day: Int, month: Int, rawYear: String?, anchor: LocalDate, forward: Boolean): LocalDate? {
        if (month !in 1..12 || day !in 1..31) return null
        if (rawYear.isNullOrBlank()) return yearless(day, month, anchor, forward)
        val y = rawYear.toInt().let { if (it < 100) 2000 + it else it }
        // A two-digit "year" far from now is not a year ("Flat 12-3-45").
        if (rawYear.length == 2 && kotlin.math.abs(y - anchor.year) > 1) return null
        return runCatching { LocalDate.of(y, month, day) }.getOrNull()
    }

    private fun monthIndex(name: String): Int = months.indexOf(name.lowercase().take(3)) + 1
    /** "may" and "mar" are ordinary words too ("2 may attend", "10 mar gaye"): as months they must be capitalised. */
    private fun monthOk(name: String): Boolean = name.lowercase().trimEnd('.').let { it != "may" && it != "mar" } || name.first().isUpperCase()

    /**
     * Every date in [text], in reading order. [anchor] is the day the text was written or
     * received. [forward]: a date with no year means the next such day (for things the owner
     * says); otherwise the nearest (for bills, which may already be overdue).
     */
    fun findAll(text: String, anchor: LocalDate, forward: Boolean = false): List<Found> {
        val out = mutableListOf<Found>()
        fun plain(m: MatchResult) = !versionBefore.containsMatchIn(text.substring(maxOf(0, m.range.first - 10), m.range.first))
        for (m in numeric.findAll(text)) if (plain(m)) make(m.groupValues[1].toInt(), m.groupValues[3].toInt(), m.groupValues[4], anchor, forward)
            ?.let { out += Found(it, m.range.first, m.value) }
        for (m in dotted.findAll(text)) if (plain(m)) make(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3], anchor, forward)
            ?.let { out += Found(it, m.range.first, m.value) }
        for (m in iso.findAll(text)) runCatching { LocalDate.of(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt()) }.getOrNull()
            ?.let { out += Found(it, m.range.first, m.value) }
        for (m in dayMonth.findAll(text)) if (monthOk(m.groupValues[2]))
            make(m.groupValues[1].toInt(), monthIndex(m.groupValues[2]), m.groupValues[3].ifBlank { m.groupValues[4] }.ifBlank { null }, anchor, forward)
                ?.let { out += Found(it, m.range.first, m.value) }
        for (m in monthDay.findAll(text)) if (monthOk(m.groupValues[1]))
            make(m.groupValues[2].toInt(), monthIndex(m.groupValues[1]), m.groupValues[3].ifBlank { null }, anchor, forward)
                ?.let { out += Found(it, m.range.first, m.value) }
        for (m in hindiDayMonth.findAll(text)) make(m.groupValues[1].toInt(), hindiMonths.getValue(m.groupValues[2]), m.groupValues[3].ifBlank { null }, anchor, forward)
            ?.let { out += Found(it, m.range.first, m.value) }
        val words = word.findAll(text).toList()
        for ((i, w) in words.withIndex()) {
            val lower = w.value.lowercase()
            val prev = words.getOrNull(i - 1)?.value?.lowercase()
            val date = when {
                lower == "today" || lower == "tonight" || lower == "आज" || lower == "aaj" -> anchor
                lower == "tomorrow" && prev == "after" -> anchor.plusDays(2)          // "day after tomorrow"
                lower == "tomorrow" -> anchor.plusDays(1)
                lower == "परसों" -> anchor.plusDays(2)
                lower in weekdays && prev == "black" -> null                           // "Black Friday sale"
                lower in weekdays && prev == "last" -> anchor.with(TemporalAdjusters.previous(weekdays.getValue(lower)))
                lower in weekdays -> anchor.with(TemporalAdjusters.nextOrSame(weekdays.getValue(lower))).let { if (prev == "next") it.plusWeeks(1) else it }
                else -> null
            } ?: continue
            out += Found(date, w.range.first, w.value)
        }
        return out.distinctBy { it.start }.sortedBy { it.start }
    }

    /** Phrases that clearly introduce a due date. */
    private val strongDue = Regex(
        "(?i)(?<!was\\s)(?<!were\\s)\\b(due\\s*date(?:\\s+is)?|due\\s+(?:on|by)|pay(?:able)?\\s+by|to\\s+be\\s+paid\\s+by|on\\s+or\\s+before|last\\s+date(?:\\s+(?:is|to\\s+pay))?|" +
            "deadline(?:\\s+is)?|debited\\s+(?:from\\s+\\S+(?:\\s+\\S+){0,3}\\s+)?on|expires?\\s+on)\\b\\s*[:\\-]?")
    private val weakDue = Regex("(?i)\\bdue\\b")
    /** Between a bare "due" and a date, these mean the date is something else ("due as on 31-10", "due. Generated on …"). */
    private val notTheDueDate = Regex("(?i)\\.|\\bas\\s+on\\b|\\bdated\\b|\\bgenerated\\b|\\bbill\\s+date\\b|\\bsince\\b")
    /** Hindi/Hinglish put the due word AFTER the date: "18 नवंबर तक", "कल तक", "kal tak", "20 Nov se pehle". */
    private val duePost = Regex("^\\s*(?:तक|से\\s+पहले|tak\\b|se\\s+pehle\\b)")
    private val kal = Regex("(?:^|\\s)(कल|kal)\\s+(?:तक|tak\\b)")
    /** "due by 3-4 days" is a span, not the 3rd of April. */
    private val rangeUnit = Regex("(?i)^\\s*(?:days?|hrs?|hours?|weeks?|months?|working|business|%)")
    private val ignoreIf = Regex("(?i)(?:please\\s+|kindly\\s+)?ignore\\s+if[^.]*\\.?")

    /**
     * The date something is DUE. First an explicit due phrase followed closely by a date
     * ("due on 18 Nov", "pay by Friday", "Due date 25/11", "last date 30-11-2026."); then a
     * bare "due" directly followed by a date ("EMI due tomorrow"); then a date followed by a
     * Hindi due word. Null when the text has no such pairing — a date merely mentioned
     * ("generated on 10 Nov", "due as on 31-10-2026") is not a due date.
     */
    fun dueDate(raw: String, anchor: LocalDate): Found? {
        val text = ignoreIf.replace(raw.take(MAX_TEXT), " ").replace(Regex("(?i)(due\\s*date)\\s*-\\s*(?=\\d)"), "$1 ")
        val dates = findAll(text, anchor)
        for (d in strongDue.findAll(text)) {
            val after = d.range.last
            dates.firstOrNull { it.start > after && it.start - after <= 12 }?.let { return it }
            // A day/month with no year is read only here, right after an explicit due phrase.
            dayMonthNoYear.find(text, minOf(text.length, after + 1))?.takeIf { it.range.first - after <= 3 && !rangeUnit.containsMatchIn(text.substring(it.range.last + 1)) }?.let { m ->
                make(m.groupValues[1].toInt(), m.groupValues[2].toInt(), null, anchor, false)?.let { return Found(it, m.range.first, m.value) }
            }
        }
        for (d in weakDue.findAll(text)) {
            val after = d.range.last
            dates.firstOrNull { it.start > after && it.start - after <= 12 && !notTheDueDate.containsMatchIn(text.substring(after + 1, it.start)) }
                ?.let { return it }
        }
        dates.firstOrNull { duePost.containsMatchIn(text.substring(it.start + it.phrase.length)) }?.let { return it }
        kal.find(text)?.let { return Found(anchor.plusDays(1), it.range.first, it.value.trim()) }
        return null
    }

    /** Notification text is read up to this length (bounds the work on a pathological message). */
    const val MAX_TEXT = 1_000
}
