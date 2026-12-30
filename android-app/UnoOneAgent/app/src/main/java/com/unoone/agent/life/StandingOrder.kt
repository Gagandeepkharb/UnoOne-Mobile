package com.unoone.agent.life

import java.time.LocalDateTime
import java.util.Locale

/**
 * Standing orders (2026-11-30): one sentence turns into work UnoOne does by itself, on time,
 * with the app closed — "every morning at 8 tell me my meetings". Pure rules. The order is the
 * owner's own words, run exactly as if typed at that time; the answer arrives as a notification.
 *
 * Strict on purpose, because a wrong match here saves a repeating job instead of answering:
 *  - the sentence must be WHEN then WHAT ("every day at 7 pm tell me the weather"), or an order
 *    given to UnoOne then WHEN ("tell me my day every evening");
 *  - the WHEN must say a time of day (a clock time with am/pm, or morning/evening…), or "every N
 *    hours"; a bare "daily" or "every day" inside a question is just a question;
 *  - the WHAT must be something UnoOne can find out and tell, never something that opens a screen,
 *    writes, or sets up another standing order.
 * Reminders ("remind me every day…") are not standing orders; the reminder lane keeps those.
 */
object StandingOrder {
    sealed interface Ask {
        /**
         * [byRule] is true when the order is one UnoOne answers by a fixed rule (calendar, weather,
         * "your day"). Only those are saved straight away. Anything else would be answered by the
         * on-phone brain, so it is read back first and saved only when the owner says "save it".
         */
        data class Make(val instruction: String, val first: LocalDateTime, val everyMs: Long, val label: String, val assumed: List<String>,
            val byRule: Boolean = true) : Ask
        data object ListAll : Ask
        data class Stop(val what: String) : Ask
        data class CannotTell(val why: String) : Ask
        /** "save it": the answer to a read-back order. Means nothing when no order is waiting. */
        data object Confirm : Ask
    }

    const val HOUR = 3_600_000L
    const val DAY = 24 * HOUR
    /** Standing orders made by a sentence carry this at the start of their id; tasks made on the Scheduled tasks screen do not. */
    const val ID_PREFIX = "so-"

    private fun rx(p: String) = Regex(p, RegexOption.IGNORE_CASE)
    private const val THINGS = "standing\\s+orders?"
    private val list = rx("^(?:what\\s+are|show(?:\\s+me)?|list|tell\\s+me|read(?:\\s+out)?)\\s+(?:all\\s+)?(?:of\\s+)?my\\s+(?:$THINGS)$")
    private val stop = rx("^(?:stop|cancel|delete|remove|end|turn\\s+off|switch\\s+off)\\s+(?:(all)\\s+)?(?:the\\s+|my\\s+)?(?:$THINGS)(?:\\s+(?:for|about|called|that\\s+says?)\\s+(.+))?$")
    private val confirm = rx("^(?:yes[,\\s]+)?(?:please\\s+)?save\\s+(?:it|the\\s+standing\\s+order)(?:\\s+please)?$")
    private const val EVERY = "every\\s+(?:day|morning|evening|night|afternoon|monday|tuesday|wednesday|thursday|friday|saturday|sunday|weekday|" +
        "(?:\\d{1,2}|two|three|four|five|six|eight|twelve)\\s+hours?|hour)"
    private val startsWithWhen = rx("^$EVERY\\b")
    private val whenAtEnd = rx("\\b$EVERY\\b(?:(?!\\bevery\\b).)*$")
    private val anyRepeat = rx("\\b(?:every|each)\\s+\\w+|\\bdaily\\b|\\bhourly\\b|\\bweekly\\b|\\beveryday\\b")
    private val hours = rx("^every\\s+(?:(\\d{1,2}|two|three|four|five|six|eight|twelve)\\s+hours?|(hour))$")
    private val numbers = mapOf("two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "eight" to 8, "twelve" to 12)
    private val lead = rx("^(?:(?:please|kindly|just|hey|ok|okay|can\\s+you|could\\s+you|will\\s+you|i\\s+want\\s+you\\s+to|i\\s+need\\s+you\\s+to|you\\s+should|and)\\s+|standing\\s+order\\s*[:,-]?\\s*|,\\s*)+")
    private val meridiem = rx("\\d\\s*(?:am|pm|a\\.m\\.?|p\\.m\\.?)(?![a-z])|\\bnoon\\b|\\bmidnight\\b")
    private val yesNo = rx("^(?:am\\s+i|do\\s+i|have\\s+i|is\\s+it|is\\s+there|are\\s+there|will\\s+it|will\\s+i|does\\s+it|aaj|kya)\\b")
    private val dotted = rx("\\b(\\d{1,2})[:.]\\d\\d\\b")
    private val partOfDay = rx("\\b(morning|afternoon|evening|night)\\b")
    private val bareHour = rx("\\bat\\s+\\d{1,2}\\b")
    /** A schedule that names a day or a span is a one-off or a limited run, which a standing order is not. */
    private val dayWord = rx("\\b(?:today|tomorrow|tonight|next|this|from|till|until|week|month|year|now)\\b")
    /** An order given to UnoOne: these may also come before the schedule. */
    private val command = rx("^(?:tell\\s+me|give\\s+me|show\\s+me|read(?:\\s+me|\\s+out)?|check|brief\\s+me(?:\\s+on)?|summari[sz]e|get\\s+me)\\b")
    /**
     * After the order verb, these make it a question to be answered now, a request for advice, or a
     * reminder ("tell me why…", "check if I can…", "tell me to drink water"), not something to
     * look up again and again.
     */
    private val clause = rx("\\b(?:why|how|whether|if|which|who|whom|what|when|where|that|should|shall|can|could|because)\\b|" +
        "^(?:tell\\s+me|give\\s+me|get\\s+me)\\s+(?:to|a\\s+call|a\\s+cab|a\\s+ride|an?\\s+(?:auto|uber|ola|taxi))\\b|^check\\s+(?:in|on|out|up|it|this|that)\\b|" +
        // An order that does something, or is two things, is not a lookup: it is never run by itself.
        "\\b(?:and|then|also|send|forward|reply|delete|remove|pay|transfer|call|email|message|text|open|book|order|post|buy|share|otp|password|passcode|pin|cvv)\\b|" +
        "^(?:tell\\s+me|give\\s+me|show\\s+me|get\\s+me|read(?:\\s+me|\\s+out)?|check|summari[sz]e)$")

    /** Is this order answered by one of the fixed rules when it runs, with no model involved? */
    fun byRule(order: String, now: LocalDateTime): Boolean = ruleForm(order, now) != null

    /** The words a fixed rule answers: the order itself, or the order without "tell me" in front ("tell me my day" → "my day"). */
    fun ruleForm(order: String, now: LocalDateTime): String? {
        fun ruled(s: String): Boolean {
            val tidy = com.unoone.agent.core.voice.SpokenCommand.clean(s)
            return CalendarAsk.parse(tidy, now.toLocalDate()) != null || WeatherAsk.parse(tidy, now.toLocalDate()) != null || MyDayIntent.match(s) != null ||
                com.unoone.agent.mail.MailAsk.parse(tidy)?.let { it.detail == null } == true ||
                com.unoone.agent.research.PublicResearch.schedulable(tidy)
        }
        if (ruled(order)) return order
        val bare = order.replaceFirst(rx("^(?:tell\\s+me|give\\s+me|show\\s+me|read\\s+me|read\\s+out|check)\\s+"), "")
        return bare.takeIf { it != order && ruled(it) }
    }

    /** Every word of a schedule: nothing else may sit between "every…" and the order ("every morning I check the news" is a statement). */
    private val wholeSchedule = rx("^every\\s+(?:(?:\\d{1,2}|two|three|four|five|six|eight|twelve)\\s+hours?|hour|" +
        "(?:day|morning|evening|night|afternoon|monday|tuesday|wednesday|thursday|friday|saturday|sunday|weekday)" +
        "(?:\\s+(?:at|by|around))?(?:\\s+(?:\\d{1,2}(?:[:.]\\d\\d)?\\s*(?:am|pm|a\\.m\\.?|p\\.m\\.?)?|noon|midnight))?" +
        "(?:\\s+(?:in\\s+the\\s+(?:morning|afternoon|evening)|at\\s+night))?)$")

    fun parse(input: String, now: LocalDateTime = LocalDateTime.now()): Ask? {
        val text = input.trim().trimEnd('.', '?', '!').replace(Regex("\\s+"), " ").replaceFirst(lead, "")
            .replaceFirst(rx("[,\\s]+(?:please|thanks|thank\\s+you)$"), "")
        if (confirm.matches(text)) return Ask.Confirm
        if (text.length !in 8..240) return null
        if (list.matches(text)) return Ask.ListAll
        stop.matchEntire(text)?.let { m ->
            val what = m.groupValues[2].trim()
            return Ask.Stop(if (m.groupValues[1].isNotEmpty() && what.isEmpty()) "all" else what)
        }
        // "remind me every day at 8…", "wake me…": the reminder lane and the Clock keep those.
        if (rx("\\bremind\\b|\\breminder\\b|\\bnote\\s+that\\b|\\bremember\\b|\\bwake\\s+me\\b|\\balarm\\b").containsMatchIn(text)) return null

        // "each morning", "everyday at 8 am", "daily at 8 am" at the very start are the same schedule words.
        val plain = text.replaceFirst(rx("^(?:each|every\\s+single)\\s+"), "every ").replaceFirst(rx("^(?:everyday|daily)\\s+(?=at\\b)"), "every day ")
        val whenFirst = startsWithWhen.containsMatchIn(plain)
        val (said, order) = (if (whenFirst) splitWhenFirst(plain, now) else splitOrderFirst(plain, now)) ?: return null
        // An order that itself repeats, or names a second schedule, is not run by itself.
        if (anyRepeat.containsMatchIn(order)) return null
        if (dayWord.containsMatchIn(said) || !wholeSchedule.matches(said.trim())) return null
        val ruled = byRule(order, now)

        hours.matchEntire(said)?.let { m ->
            val n = if (m.groupValues[2].isNotEmpty()) 1 else m.groupValues[1].toIntOrNull() ?: numbers[m.groupValues[1].lowercase(Locale.ROOT)] ?: return null
            if (n !in 1..23) return null
            return Ask.Make(order, now.plusHours(n.toLong()).withSecond(0).withNano(0), n * HOUR,
                if (n == 1) "every hour, day and night," else "every $n hours, day and night,", emptyList(), ruled)
        }

        // "every afternoon" is every day at 3 pm unless a time is said with it.
        val afternoon = rx("^every\\s+afternoon\\b").containsMatchIn(said)
        val part = partOfDay.find(said)?.groupValues?.get(1)?.lowercase(Locale.ROOT)
        val dot = dotted.find(said)
        val saysMeridiem = meridiem.containsMatchIn(said)
        // "8:30" alone could be either half of the day; "20:30" could not.
        val saysClock = saysMeridiem || (dot != null && (dot.groupValues[1].toInt() >= 13 || part != null))
        // "every Monday am I free", "every evening is it hot in Chennai": a yes/no question about a
        // recurring time is a question to answer now, unless a clock time makes it a schedule.
        if (!saysClock && yesNo.containsMatchIn(order)) return null
        if (dot != null && !saysClock || (!saysClock && part == null) || (!saysClock && bareHour.containsMatchIn(said) && part == null)) {
            // "is it safe to take this every day" is a question. Only a sentence that opens with the
            // schedule and goes on to an order is asked for the missing time.
            if (!whenFirst) return null
            return Ask.CannotTell(when {
                bareHour.containsMatchIn(said) || dot != null -> "In the morning or the evening? Say it with am or pm, like \"every day at 8 am $order\". Nothing was saved."
                meridiem.containsMatchIn(order) || dotted.containsMatchIn(order) -> "Say the time right after the day, like \"every day at 6 pm tell me the weather\". Nothing was saved."
                else -> "At what time? Say it like \"every day at 8 am $order\". Nothing was saved."
            })
        }
        // An order for the brain is never placed on an hour UnoOne picked: "every night" alone is not enough for those.
        if (!ruled && !saysClock) {
            return if (whenFirst) Ask.CannotTell("Say the time with am or pm, like \"every day at 8 am $order\". Nothing was saved.") else null
        }

        val schedule = if (!afternoon) said else if (saysClock || bareHour.containsMatchIn(said)) said.replaceFirst(rx("^every\\s+afternoon"), "every day")
            else said.replaceFirst(rx("^every\\s+afternoon"), "every day at 3 pm")
        val at = WhenParser.parse(schedule, now) ?: return null
        // Words in the schedule that were not understood: this is not a schedule after all.
        if (at.unclear || at.rest.trim().trim(',', '-', ':').isNotBlank()) return null
        // "every morning at 8 pm", "every evening at 12": the two halves disagree, so neither is taken.
        val hour = at.at.hour
        val fits = when (part) {
            "morning" -> hour in 3..11
            "afternoon" -> hour in 12..17
            "evening" -> hour in 16..22
            "night" -> hour >= 18 || hour <= 4
            else -> true
        }
        if (!fits) return if (!whenFirst) null else
            Ask.CannotTell("\"${said.trim()}\" does not fit together. Say the time with am or pm, like \"every day at 8 pm $order\". Nothing was saved.")
        val every = when (at.repeat) {
            WhenParser.Repeat.DAILY -> DAY
            WhenParser.Repeat.WEEKLY -> 7 * DAY
            WhenParser.Repeat.WEEKDAYS, WhenParser.Repeat.MONTHLY ->
                return Ask.CannotTell("I can repeat a standing order every day, every week on one day, or every few hours — not on weekdays only or monthly yet. Nothing was saved.")
            WhenParser.Repeat.NONE -> return null
        }
        val assumed = if (afternoon && !saysClock && !bareHour.containsMatchIn(said)) listOf("afternoon → 3:00 PM") else at.assumed
        return Ask.Make(order, at.at, every, "${WhenParser.say(at.repeat, at.at)} at ${WhenParser.clock(at.at.toLocalTime())},", assumed, ruled)
    }

    /**
     * "every day at 7 pm, what's the weather tomorrow": the schedule is the LONGEST run of schedule
     * words from the start, and everything after it must be the order. (Splitting at the first
     * place an order could begin cut "…at 7 pm weather" into "…at 7" and "pm weather".)
     */
    private fun splitWhenFirst(text: String, now: LocalDateTime): Pair<String, String>? {
        var i = text.length - 1
        while (i > 0) {
            if (text[i] == ' ' && wholeSchedule.matches(text.substring(0, i).trim().trimEnd(','))) {
                val order = order(text.substring(i + 1), now) ?: return null
                return text.substring(0, i).trim().trimEnd(',') to order
            }
            i--
        }
        return null
    }

    /** "tell me my day every evening": an order to UnoOne, then the schedule to the end of the sentence. */
    private fun splitOrderFirst(text: String, now: LocalDateTime): Pair<String, String>? {
        val m = whenAtEnd.find(text) ?: return null
        val order = order(text.substring(0, m.range.first), now) ?: return null
        // A question that merely ends in "every day" is a question, whatever rule could answer its start.
        if (!command.containsMatchIn(text.replaceFirst(lead, ""))) return null
        return m.value.trim() to order
    }

    /**
     * What may be run again and again: something a fixed rule answers ("what's the weather
     * tomorrow", "do I have any meetings today"), or a plain order to look something up ("check
     * the gold price"). Never a question for advice, a statement, or a reminder in disguise.
     */
    private fun order(rest: String, now: LocalDateTime): String? {
        val order = rest.replace(Regex("\\s+"), " ").trim().trim(',', '-', ':').trim().replaceFirst(lead, "").trim()
        if (order.length !in 6..200) return null
        ruleForm(order, now)?.let { return it }
        if (!command.containsMatchIn(order) || clause.containsMatchIn(order)) return null
        return order
    }

    private val filler = setOf("the", "one", "for", "about", "that", "says", "say", "called", "order", "standing")
    private fun words(s: String) = s.lowercase(Locale.ROOT).split(Regex("[^\\p{L}\\p{N}']+")).filter { it.isNotEmpty() }

    /** Does the owner's description pick out this order? Whole words only; the order's own text always does. */
    fun matches(what: String, instruction: String): Boolean {
        val said = words(what)
        val has = words(instruction)
        if (said.isEmpty()) return false
        if (said == has) return true
        val key = said.filter { it.length > 2 && it !in filler }
        return key.isNotEmpty() && key.all { it in has }
    }

    /** A few words that are certain to pick this order out again. */
    fun handle(instruction: String): String {
        val key = words(instruction).filter { it.length > 2 && it !in filler }
        return if (key.isEmpty()) instruction else key.takeLast(2).joinToString(" ")
    }

    fun saySaved(make: Ask.Make, now: LocalDateTime, canNotify: Boolean): String {
        val guessed = if (make.assumed.isEmpty()) "" else " I took " + make.assumed.joinToString(" and ") + "."
        val blocked = if (canNotify) "" else " Notifications are switched off for UnoOne, so you will not get the answer until you turn them on in the phone's settings."
        return "Standing order saved. ${make.label.replaceFirstChar { it.titlecase(Locale.ROOT) }} I will answer \"${make.instruction}\" and put the answer in a notification. " +
            "First run about ${WhenParser.say(make.first, now)}.$guessed$blocked To end it, say \"stop the standing order for ${handle(make.instruction)}\"."
    }

    /**
     * Read back, not saved. Every standing order is kept only on a clear "save it": a sentence
     * taken for an order by mistake then costs one odd reply, never a job that repeats for weeks.
     */
    fun sayConfirm(make: Ask.Make, now: LocalDateTime): String {
        val how = if (make.byRule) "I would answer \"${make.instruction}\"" else "I would put \"${make.instruction}\" to the on-phone brain"
        val guessed = if (make.assumed.isEmpty()) "" else " I took " + make.assumed.joinToString(" and ") + "."
        return "Not saved yet. This would be a standing order: ${make.label.trimEnd(',')} $how and show you the answer in a notification, " +
            "first about ${WhenParser.say(make.first, now)}.$guessed Say \"save it\" to keep it. If you say anything else, it is dropped."
    }
}
