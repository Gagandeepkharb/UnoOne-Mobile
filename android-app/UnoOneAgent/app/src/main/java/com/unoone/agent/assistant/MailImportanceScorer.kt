package com.unoone.agent.assistant

/**
 * D2 (2026-11-15 owner digest round): the local read-only mail importance scorer behind the
 * "What matters today" digest section. Pure, deterministic, explanation-carrying — NO model
 * calls and NO invented content: an item is scored only from words that actually appear in
 * the captured Gmail/Calendar arrival or the due fields of a local reminder row on this
 * phone. Each scored item carries ONE short honest reason ("today", "deadline word",
 * "from your calendar") so the ranking can be checked against its source by hand, mirroring
 * [com.unoone.agent.organizer.OrganizerUrgency] ("a visible lexical hint, NOT verification").
 *
 * Recency discipline: stale arrivals are NOT resurfaced forever. Gmail items count only
 * within [GMAIL_MAX_AGE_HOURS] of landing; Calendar items within [CALENDAR_MAX_AGE_HOURS];
 * reminders only while outstanding and inside the due windows below. A Gmail message that
 * carries no substantive word does NOT score — small talk is never promoted to "what
 * matters" just for being recent.
 */
object MailImportanceScorer {
    /** Section size bounded to the same cap the arrival lines use. */
    const val MAX_ITEMS = DigestPolicy.MAX_LINES

    const val GMAIL_MAX_AGE_HOURS = 72L
    const val CALENDAR_MAX_AGE_HOURS = 48L
    const val REMINDER_LOOKAHEAD_HOURS = 48L
    const val REMINDER_OVERDUE_MAX_DAYS = 7L

    const val CHANNEL_GMAIL = "gmail"
    const val CHANNEL_CALENDAR = "calendar"
    const val CHANNEL_REMINDER = "reminder"

    /** Deadline/urgency words — every match is a word that literally appeared in the text. */
    val DEADLINE_WORDS = listOf(
        "urgent", "deadline", "due", "expires", "expire", "last date", "submit",
        "apply before", "final notice", "overdue", "action required", "immediately",
    )

    /** Payment words — a separate reason so the digest reads honestly about money mail. */
    val PAYMENT_WORDS = listOf("bill", "invoice", "payment", "fee", "emi", "unpaid", "renewal")

    /** Schedule words — Calendar notifications and "today"-shaped lines. */
    val SCHEDULE_WORDS = listOf("today", "tonight", "tomorrow")

    /** A literal today/tomorrow mention outranks the calendar-only scheduled fallback. */
    const val SCHEDULE_SCORE = 35
    const val CALENDAR_FALLBACK_SCORE = 30

    /** One scored candidate: heading/snippet carry the SAME bounded clips as digest lines. */
    data class Scored(
        val heading: String,
        val snippet: String,
        val reason: String,
        val score: Int,
        val channel: String,
    )

    /** One input source row (already derived; no storage types here so JVM tests stay pure). */
    data class Item(
        val channel: String,
        val sender: String,
        val text: String,
        val postedAt: Long,
        /** Local reminders only; null for arrivals (their due-ness lives in their own words). */
        val dueAt: Long? = null,
    )

    /** Score one item against [now], or null when it honestly does not matter today. */
    fun score(item: Item, now: Long): Scored? {
        val combined = "${item.sender} ${item.text}".lowercase(java.util.Locale.ROOT)
        val hour = 60L * 60_000L
        when (item.channel) {
            CHANNEL_GMAIL -> {
                if (now - item.postedAt > GMAIL_MAX_AGE_HOURS * hour) return null
                val deadline = DEADLINE_WORDS.firstOrNull { wordRegex(it).containsMatchIn(combined) }
                if (deadline != null) return scored(item, "deadline word", 20)
                if (SCHEDULE_WORDS.any { wordRegex(it).containsMatchIn(combined) })
                    return scored(item, "today", SCHEDULE_SCORE)
                val payment = PAYMENT_WORDS.firstOrNull { wordRegex(it).containsMatchIn(combined) }
                if (payment != null) return scored(item, "payment word", 15)
                // No substantive word → small talk never becomes "what matters".
                return null
            }
            CHANNEL_CALENDAR -> {
                if (now - item.postedAt > CALENDAR_MAX_AGE_HOURS * hour) return null
                if (SCHEDULE_WORDS.any { wordRegex(it).containsMatchIn(combined) })
                    return scored(item, "today", SCHEDULE_SCORE)
                // An event the phone's calendar surfaced within the window is scheduled by
                // definition — one stable reason, never an invented date.
                return scored(item, "scheduled", CALENDAR_FALLBACK_SCORE)
            }
            CHANNEL_REMINDER -> {
                val due = item.dueAt ?: return null
                val dueToday = endOfToday(now)
                val lookahead = REMINDER_LOOKAHEAD_HOURS * hour
                return when {
                    due < now -> {
                        if (now - due > REMINDER_OVERDUE_MAX_DAYS * 24 * hour) return null
                        scored(item, "overdue", 60)
                    }
                    due <= dueToday -> scored(item, "due today", 50)
                    due <= now + lookahead ->
                        scored(item, "due soon", 40 - toIntSafe((due - now) / hour))
                    else -> null
                }
            }
            else -> return null
        }
    }

    private fun toIntSafe(v: Long): Int = v.coerceAtLeast(0L).coerceAtMost(20L).toInt()

    /** Ranked ≤[maxItems] — deterministic: score desc, then original input order. */
    fun rank(items: List<Item>, now: Long, maxItems: Int = MAX_ITEMS): List<Scored> =
        items.withIndex()
            .mapNotNull { (index, item) -> score(item, now)?.let { it to index } }
            .sortedWith(compareByDescending<Pair<Scored, Int>> { it.first.score }.thenBy { it.second })
            .map { it.first }
            .take(maxItems.coerceAtLeast(0))

    private fun scored(item: Item, reason: String, points: Int) = Scored(
        heading = item.sender.ifBlank { channelLabel(item.channel) }.take(DigestPolicy.MAX_SENDER),
        snippet = item.text.take(DigestPolicy.MAX_SNIPPET),
        reason = reason,
        score = points,
        channel = item.channel,
    )

    private fun channelLabel(channel: String) = when (channel) {
        CHANNEL_GMAIL -> "Gmail"
        CHANNEL_CALENDAR -> "Calendar"
        CHANNEL_REMINDER -> "Reminder"
        else -> channel
    }

    private fun wordRegex(word: String) = Regex("(?i)\\b" + Regex.escape(word) + "\\b")

    /** Local end-of-day boundary for "due today"; pure via java.util.Calendar. */
    fun endOfToday(now: Long): Long {
        val cal = java.util.Calendar.getInstance()
        cal.timeInMillis = now
        cal.set(java.util.Calendar.HOUR_OF_DAY, 23)
        cal.set(java.util.Calendar.MINUTE, 59)
        cal.set(java.util.Calendar.SECOND, 59)
        cal.set(java.util.Calendar.MILLISECOND, 999)
        return cal.timeInMillis
    }
}
