package com.unoone.agent.life

import java.time.Instant
import java.time.ZoneId

/**
 * When UnoOne opens the owner's day by itself (the brief arrives; the owner does not have to
 * ask). Pure, JVM-tested. Once per local day, in the morning window only — a phone switched
 * on at 9 pm does not get a "morning" brief — never during quiet hours, and never when the
 * brief has nothing to say (an empty brief is silence, not a notification).
 */
object MorningBrief {
    const val FROM_HOUR = 7
    const val UNTIL_HOUR = 12

    fun dayStamp(now: Long, zone: ZoneId): Int = Instant.ofEpochMilli(now).atZone(zone).let { it.year * 1000 + it.dayOfYear }

    /** Should the sweep compose today's brief now? [lastDay] = the day stamp of the last one.
     *  2026-11-26, owner request: the window is user-configurable ([fromHour]/[untilHour] local
     *  hours, from AssistantPrefs). DEFENSIVE: out-of-range or inverted arguments fall back to the
     *  shipped 7..12 window — a corrupt setting can never disable or mis-schedule the brief. */
    /** A brief delivered after its window is visibly marked late so the owner can trust the timing. */
    fun due(
        now: Long,
        zone: ZoneId,
        lastDay: Int,
        assistantEnabled: Boolean,
        quietHours: Boolean,
        fromHour: Int = FROM_HOUR,
        untilHour: Int = UNTIL_HOUR,
    ): Pair<Boolean, Boolean> {
        var from = fromHour
        var until = untilHour
        if (from !in 0..23 || until !in 1..24 || from >= until) {
            from = FROM_HOUR; until = UNTIL_HOUR
        }
        if (!assistantEnabled || quietHours) return false to false
        val hour = Instant.ofEpochMilli(now).atZone(zone).hour
        // 2026-12-22 daily-lane audit item 2 (catch-up brief): a phone asleep or dead through its
        // window still gets THE brief the same day, once per day stamp, marked "sent late" —
        // never after local 23:00, which stays quiet until the next live window.
        val inWindow = hour in from until until
        // Never an evening brief: the missed morning brief arrives in the six hours after
        // its window (by early afternoon at the latest for the default window), then a new day.
        val lateCatchUp = hour >= until && hour < minOf(until + 6, 23) // never after local 23:00
        val late = lateCatchUp
        return ((inWindow || lateCatchUp) && dayStamp(now, zone) != lastDay) to late
    }

    /** An empty brief is never pushed. */
    fun worthPosting(brief: DayBrief.Brief): Boolean = brief.lines > 0

    fun notificationText(brief: DayBrief.Brief, sentLate: Boolean = false): String =
        (if (sentLate) "Your morning brief, sent late. " else "") +
            brief.spoken.removePrefix("Here's your day. ").removeSuffix(" The full brief is on screen.").trim()
                .ifBlank { "Open UnoOne for your day." }

    /** Shown on a locked screen: a count only — no amounts, names or messages. */
    fun lockedText(brief: DayBrief.Brief): String = "${brief.lines} item${if (brief.lines == 1) "" else "s"} in your brief. Unlock to read."
}
