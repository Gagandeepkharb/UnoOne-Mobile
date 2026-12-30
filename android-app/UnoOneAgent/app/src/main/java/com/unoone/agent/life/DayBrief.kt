package com.unoone.agent.life

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * "Your day" — the brief a human assistant would open the day with, built ONLY from what is on
 * this phone, with a source on every line and a plain statement of what it is based on and what
 * it cannot see. Pure (no Android, no model), JVM-tested.
 *
 * Honesty rules, each covered by a test:
 *  - a section with data in scope and nothing found says so; a section whose source UnoOne could
 *    not read says THAT instead (it never reads as "nothing to do");
 *  - "may need a reply" never claims the owner has not replied — UnoOne only sees what arrived;
 *  - nothing is sent, saved or changed by composing a brief.
 */
object DayBrief {
    enum class Kind { DAY, BILLS, PROMISES, WAITING }

    data class Event(val title: String, val start: Long, val end: Long, val allDay: Boolean)
    data class Reminder(val title: String, val dueAt: Long)
    data class Promise(val text: String, val source: String)
    /** Something the owner asked UnoOne to remember that is about a particular day. */
    data class Remembered(val text: String, val on: LocalDate, val toldAt: Long)

    data class Inputs(
        val now: Long,
        val zone: ZoneId,
        /** null = calendar permission not granted / read failed (unknown, not "free"). */
        val events: List<Event>?,
        val reminders: List<Reminder>,
        /** null = notification access not granted, so bills and messages are unknown. */
        val signals: List<LifeFacts.Signal>?,
        val promises: List<Promise>,
        /** Oldest captured notification still held, for the "based on" line. */
        val signalsSince: Long? = null,
        val remembered: List<Remembered> = emptyList(),
        /** Notification access IS granted but the read failed — different from "access is off". */
        val signalsReadFailed: Boolean = false,
        /** false = the reminders / notes read failed: unknown, never "none". */
        val remindersReadable: Boolean = true,
        val notesReadable: Boolean = true,
        val rememberedReadable: Boolean = true,
    )

    data class Brief(val kind: Kind, val text: String, val spoken: String, val lines: Int)

    private val clock = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)
    private val longDay = DateTimeFormatter.ofPattern("EEEE, d MMMM", Locale.ENGLISH)
    private val shortDay = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)
    private val weekday = DateTimeFormatter.ofPattern("EEEE", Locale.ENGLISH)

    private fun at(ms: Long, zone: ZoneId) = Instant.ofEpochMilli(ms).atZone(zone)
    private fun time(ms: Long, zone: ZoneId) = at(ms, zone).format(clock)

    /** "today 9:14 AM", "yesterday 6:02 PM", "Sat 4:10 PM", "3 Nov". */
    internal fun whenLabel(ms: Long, now: Long, zone: ZoneId): String {
        val d = at(ms, zone).toLocalDate(); val today = at(now, zone).toLocalDate()
        return when (ChronoUnit.DAYS.between(d, today)) {
            0L -> "today ${time(ms, zone)}"
            1L -> "yesterday ${time(ms, zone)}"
            in 2L..6L -> "${at(ms, zone).format(DateTimeFormatter.ofPattern("EEE", Locale.ENGLISH))} ${time(ms, zone)}"
            else -> d.format(shortDay)
        }
    }

    /** "overdue since 12 Nov", "due today", "due tomorrow", "due Friday", "due 28 Nov". */
    internal fun dueLabel(due: LocalDate?, today: LocalDate): String = when {
        due == null -> "no due date seen"
        due.isBefore(today) -> "overdue since ${due.format(shortDay)}"
        due == today -> "due today"
        due == today.plusDays(1) -> "due tomorrow"
        ChronoUnit.DAYS.between(today, due) <= 6 -> "due ${due.format(weekday)}"
        else -> "due ${due.format(shortDay)}"
    }

    private const val MAX = 5
    private fun more(total: Int) = if (total > MAX) "\n• …and ${total - MAX} more" else ""

    fun compose(kind: Kind, input: Inputs): Brief {
        val zone = input.zone
        val today = at(input.now, zone).toLocalDate()
        val dayEnd = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val sections = mutableListOf<String>()
        val spoken = mutableListOf<String>()
        var lines = 0

        // ---- Today: calendar + reminders -------------------------------------------------
        if (kind == Kind.DAY) {
            val body = StringBuilder()
            // Still relevant today: a timed event that has not ended yet, or an all-day event whose
            // DATE covers today. (All-day instances are stored as UTC midnights, so yesterday's
            // all-day event must not leak into today in a timezone ahead of UTC.)
            val events = input.events?.filter { e ->
                if (e.allDay) {
                    val from = Instant.ofEpochMilli(e.start).atZone(java.time.ZoneOffset.UTC).toLocalDate()
                    val until = Instant.ofEpochMilli(e.end).atZone(java.time.ZoneOffset.UTC).toLocalDate()
                    !today.isBefore(from) && today.isBefore(until)
                } else e.start < dayEnd && e.end > input.now
            }?.sortedWith(compareBy({ !it.allDay }, { it.start }))
            if (events == null) body.append("• Calendar: UnoOne could not read your calendar (no permission, or the read failed), so events are unknown — not \"free\".\n")
            else events.take(MAX).forEach { e ->
                val startDay = at(e.start, zone).toLocalDate(); val endDay = at(e.end, zone).toLocalDate()
                fun dayName(d: LocalDate) = when (d) { today.minusDays(1) -> "yesterday"; today.plusDays(1) -> "tomorrow"; else -> d.format(shortDay) }
                body.append(when {
                    e.allDay -> "• All day  ${e.title}  (calendar)\n"
                    startDay.isBefore(today) && endDay.isAfter(today) -> "• All of today, until ${dayName(endDay)} ${time(e.end, zone)}  ${e.title}  (calendar, started ${dayName(startDay)})\n"
                    startDay.isBefore(today) -> "• Until ${time(e.end, zone)}  ${e.title}  (calendar, started ${dayName(startDay)})\n"
                    endDay.isAfter(today) -> "• ${time(e.start, zone)} – ${dayName(endDay)} ${time(e.end, zone)}  ${e.title}  (calendar)\n"
                    e.start <= input.now -> "• Now, until ${time(e.end, zone)}  ${e.title}  (calendar)\n"
                    else -> "• ${time(e.start, zone)} – ${time(e.end, zone)}  ${e.title}  (calendar)\n"
                })
            }
            val due = input.reminders.filter { it.dueAt < dayEnd }.sortedBy { it.dueAt }
            if (!input.remindersReadable) body.append("• Reminders: could not be read just now, so they are unknown.\n")
            due.take(MAX).forEach { r ->
                val d = at(r.dueAt, zone).toLocalDate()
                body.append("• Reminder: ${r.title} — " +
                    (if (r.dueAt < input.now && d.isBefore(today)) "overdue since ${d.format(shortDay)}"
                    else if (r.dueAt < input.now) "was due ${time(r.dueAt, zone)}" else "due ${time(r.dueAt, zone)}") + "\n")
            }
            val count = (events?.size ?: 0) + due.size
            lines += count
            if (events != null && input.remindersReadable && count == 0) body.append("• Nothing more on your calendar or reminders for today.\n")
            val hidden = maxOf(0, (events?.size ?: 0) - MAX) + maxOf(0, due.size - MAX)
            sections += "Today\n" + body.toString().trimEnd() + if (hidden > 0) "\n• …and $hidden more" else ""
            val unknown = listOfNotNull("your calendar".takeIf { events == null }, "your reminders".takeIf { !input.remindersReadable })
            spoken += (when {
                count == 0 && unknown.isEmpty() -> "Nothing more is on your calendar or reminders today."
                count == 0 -> ""
                else -> "You have $count thing${if (count == 1) "" else "s"} on today" +
                    (events?.firstOrNull()?.let { ", first ${it.title}" + if (it.allDay || it.start <= input.now) "" else " at ${time(it.start, zone)}" } ?: "") + "."
            } + if (unknown.isEmpty()) "" else " I can't see ${unknown.joinToString(" or ")}.").trim()
        }

        // ---- Remembered for today / tomorrow -------------------------------------------------
        // ---- From your messages: learned by itself, nothing stored ------------------------------
        if (kind == Kind.DAY && input.signals != null) {
            val coming = MessageLearner.upcoming(LifeFacts.personalMessages(input.signals, includeMail = true), input.now, zone)
            if (coming.isNotEmpty()) {
                lines += coming.size
                sections += "From your messages\n" + coming.joinToString("\n") {
                    "• ${it.from}: \"${it.text}\" — ${if (it.on == today) "today" else "tomorrow"}  (${it.via}, ${whenLabel(it.at, input.now, zone)})"
                } + "\n  Read from the message itself. Say \"what should I remember\" to choose any to keep."
                spoken += "${coming.size} message${if (coming.size == 1) " mentions" else "s mention"} today or tomorrow, the first from ${coming.first().from}."
            }
        }
        if (kind == Kind.DAY && !input.rememberedReadable) spoken += "I couldn't read what you asked me to remember just now."
        if (kind == Kind.DAY && !input.rememberedReadable) sections += "You asked me to remember\n• Unknown: what you asked me to remember could not be read just now."
        if (kind == Kind.DAY) {
            val due = input.remembered.filter { it.on == today || it.on == today.plusDays(1) }.sortedBy { it.on }
            if (due.isNotEmpty()) {
                lines += due.size
                sections += "You asked me to remember\n" + due.take(MAX).joinToString("\n") {
                    "• \"${it.text}\" — ${if (it.on == today) "today" else "tomorrow"}  (you told me ${whenLabel(it.toldAt, input.now, zone)})"
                } + more(due.size)
                val forToday = due.count { it.on == today }; val forTomorrow = due.size - forToday
                spoken += "You asked me to remember " + listOfNotNull(
                    "$forToday thing${if (forToday == 1) "" else "s"} for today".takeIf { forToday > 0 },
                    "$forTomorrow for tomorrow".takeIf { forTomorrow > 0 && forToday > 0 },
                    "$forTomorrow thing${if (forTomorrow == 1) "" else "s"} for tomorrow".takeIf { forTomorrow > 0 && forToday == 0 },
                ).joinToString(" and ") + "."
            }
        }

        // ---- Bills ------------------------------------------------------------------------
        if (kind == Kind.DAY || kind == Kind.BILLS) {
            val signals = input.signals
            if (signals == null) {
                sections += "Bills\n• Unknown: " + (if (input.signalsReadFailed) "UnoOne could not read its captured notifications just now, so it cannot see bills."
                    else "UnoOne has no notification access, so it cannot see bills. Turn it on in Notification intake.")
                spoken += if (input.signalsReadFailed) "I couldn't read your notifications just now, so bills and messages are unknown."
                    else "I can't see bills or messages because notification access is off."
            } else {
                val bills = LifeFacts.bills(signals, zone, today)
                lines += bills.size
                sections += "Bills\n" + if (bills.isEmpty()) "• None seen in the notifications this phone captured."
                else bills.take(MAX).joinToString("\n") { b ->
                    "• ${b.name} — ${b.amount} — ${dueLabel(b.due, today)}  (${b.source.label}, ${whenLabel(b.source.at, input.now, zone)})"
                } + more(bills.size)
                spoken += if (bills.isEmpty()) (if (kind == Kind.BILLS) "I haven't seen any bills in your notifications." else "")
                else "${bills.size} bill${if (bills.size == 1) " needs" else "s need"} attention: " +
                    bills.first().let { "${it.name}, ${it.amount.removePrefix("₹")} rupees, ${dueLabel(it.due, today)}" } + "."
            }
        }

        // ---- Promises ---------------------------------------------------------------------
        if (kind == Kind.DAY || kind == Kind.PROMISES) {
            lines += input.promises.size
            sections += "Promises you wrote down\n" + if (!input.notesReadable) "• Unknown: your notes could not be read just now."
            else if (input.promises.isEmpty()) "• None found in your notes without a reminder."
            else input.promises.take(MAX).joinToString("\n") { "• \"${it.text}\"  (${it.source}; no reminder set)" } + more(input.promises.size)
            spoken += if (!input.notesReadable) "I couldn't read your notes just now, so promises are unknown."
            else if (input.promises.isEmpty()) (if (kind == Kind.PROMISES) "I found no promises in your notes without a reminder." else "")
            else "You wrote down ${input.promises.size} promise${if (input.promises.size == 1) "" else "s"} without a reminder."
        }

        // ---- May need a reply -------------------------------------------------------------
        if (kind == Kind.DAY || kind == Kind.WAITING) {
            val signals = input.signals
            if (signals == null) {
                if (kind == Kind.DAY) sections += "May need a reply\n• Unknown: UnoOne cannot see your messages (see Bills above)."
                if (kind == Kind.WAITING) {
                    sections += "May need a reply\n• Unknown: " + (if (input.signalsReadFailed) "UnoOne could not read its captured notifications just now."
                        else "UnoOne has no notification access, so it cannot see messages.")
                    spoken += if (input.signalsReadFailed) "I couldn't read your notifications just now." else "I can't see your messages because notification access is off."
                }
            } else {
                val asks = LifeFacts.asks(signals, input.now)
                lines += asks.size
                sections += "May need a reply\n" + (if (asks.isEmpty()) "• No recent question or request seen in your chats."
                else asks.take(MAX).joinToString("\n") { "• ${it.from}: \"${it.text}\"  (${it.source.label}, ${whenLabel(it.source.at, input.now, zone)})" } + more(asks.size)) +
                    (if (asks.isNotEmpty()) "\n  UnoOne sees what arrived, not what you sent — you may have replied already." +
                        (asks.firstOrNull { it.source.label == "WhatsApp" }?.let { "\n  Say \"reply to ${it.from} saying …\" and I'll prepare it for you to send." } ?: "") else "")
                spoken += if (asks.isEmpty()) (if (kind == Kind.WAITING) "I haven't seen a recent question or request in your chats." else "")
                else "${asks.size} ${if (asks.size == 1) "person" else "people"} may be waiting for a reply: ${asks.take(3).joinToString(", ") { it.from }}."
                // Follow-ups: someone said they would do something, and nothing has come from them since.
                val owed = LifeFacts.promisedToYou(signals, input.now, zone)
                if (owed.isNotEmpty()) {
                    lines += owed.size
                    sections += "You may want to follow up\n" + owed.take(MAX).joinToString("\n") {
                        "• ${it.from} said: \"${it.text}\"  (${it.source.label}, ${whenLabel(it.source.at, input.now, zone)}) — nothing from ${it.from} since."
                    } + more(owed.size) + "\n  UnoOne sees chat notifications only — they may have done it another way."
                    spoken += "You may want to follow up with ${owed.take(3).joinToString(", ") { it.from }}."
                }
            }
        }

        // ---- What this is based on --------------------------------------------------------
        val basis = buildString {
            append("Based on: ")
            val parts = mutableListOf<String>()
            if (kind == Kind.DAY || kind == Kind.BILLS || kind == Kind.WAITING) parts += input.signals?.let { s ->
                "the newest ${s.size} notification${if (s.size == 1) "" else "s"} this phone captured" +
                    (input.signalsSince?.let { " (since ${whenLabel(it, input.now, zone)})" } ?: "")
            } ?: if (input.signalsReadFailed) "no notifications (they could not be read)" else "no notifications (access is off)"
            if (kind == Kind.DAY || kind == Kind.PROMISES) parts += if (input.notesReadable) "your notes" else "no notes (they could not be read)"
            if (kind == Kind.DAY && input.remembered.isNotEmpty()) parts += "what you asked me to remember"
            if (kind == Kind.DAY) {
                parts += if (input.remindersReadable) "your reminders" else "no reminders (they could not be read)"
                parts += if (input.events != null) "your calendar" else "no calendar (it could not be read)"
            }
            append(parts.joinToString(", ")).append(". ")
            if (kind != Kind.PROMISES) append("A bill or message that never showed a notification is not included. ")
            append("Nothing was sent or changed.")
        }

        val title = when (kind) {
            Kind.DAY -> "Your day — ${today.format(longDay)}"
            Kind.BILLS -> "Bills UnoOne has seen"
            Kind.PROMISES -> "Promises you wrote down"
            Kind.WAITING -> "People who may be waiting"
        }
        val body = if (kind == Kind.DAY) sections.joinToString("\n\n")
        else sections.joinToString("\n\n") { it.substringAfter('\n') }   // single-topic answers drop the repeated heading
        val spokenText = (listOf(if (kind == Kind.DAY) "Here's your day." else "") + spoken).filter { it.isNotBlank() }
            .joinToString(" ") + if (kind == Kind.DAY) " The full brief is on screen." else ""
        return Brief(kind, "$title\n\n$body\n\n$basis", spokenText.trim(), lines)
    }
}
