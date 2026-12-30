package com.unoone.agent.life

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import com.unoone.agent.assistant.CommitmentDetector
import com.unoone.agent.notifications.NotificationIntake
import com.unoone.agent.storage.db.UnoOneDatabase
import java.time.ZoneId

/**
 * Gathers what is on this phone for [DayBrief] — READ ONLY. It uses the same read-only DAO
 * queries and the same device-calendar read the Organizer already uses; it writes nothing,
 * sends nothing and loads no model. Every source that cannot be read is passed as "unknown"
 * (null), never as "empty".
 */
class MyDayService(private val context: Context, private val db: UnoOneDatabase, private val keeper: KeeperService? = null) {

    suspend fun brief(kind: DayBrief.Kind, now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): DayBrief.Brief {
        val brief = DayBrief.compose(kind, gather(now, zone))
        // Said plainly, first: a reminder that was not shown on time.
        val missed = if (kind == DayBrief.Kind.DAY) keeper?.missed(now).orEmpty() else emptyList()
        if (missed.isEmpty()) return brief
        val head = "Late or not shown:\n" + missed.joinToString("\n") { "• $it" } + "\n" + LATE_HELP
        return brief.copy(text = head + "\n\n" + brief.text, spoken = "${missed.size} reminder${if (missed.size == 1) " was" else "s were"} late or not shown. " + brief.spoken, lines = brief.lines + missed.size)
    }

    internal suspend fun gather(now: Long, zone: ZoneId): DayBrief.Inputs {
        val today = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val dayStart = today.atStartOfDay(zone).toInstant().toEpochMilli()
        val dayEnd = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()

        // Every read that fails is passed on as UNKNOWN — never as an empty list.
        val granted = NotificationIntake.isGranted(context)
        val rows = if (granted) attempt { db.notificationEventDao().recent(SIGNAL_LIMIT) }.getOrNull() else null
        val signals = rows?.map { LifeFacts.Signal(it.packageName, it.title, it.text, it.postedAt) }

        val allReminders = attempt { db.localReminderDao().snapshot().filter { it.state !in setOf("DONE", "CANCELLED") } }.getOrNull()
        val reminders = allReminders.orEmpty().filter { it.dueAt < dayEnd && now - it.dueAt <= OVERDUE_WINDOW_MS }
            .map { DayBrief.Reminder(it.title, it.dueAt) }

        val notes = attempt { db.noteDao().recent(50).map { it.title to it.content } }.getOrNull()
        // Without the reminders, "has no reminder" cannot be known — so promises are unknown too.
        // Promises the owner dismissed ("stop reminding me about …") are never shown again.
        val dismissed = dismissedKeys()
        val promises = if (notes == null || allReminders == null) emptyList() else CommitmentDetector.resurface(
            notes = notes, memories = emptyList(), reminderTitles = allReminders.orEmpty().map { it.title }, max = 12,
        ).filter { com.unoone.agent.assistant.AssistantSweepEngine.commitmentKey(it.text) !in dismissed }.take(5).map { DayBrief.Promise(it.text, it.source) }

        val remembered = attempt {
            val facts = db.memoryDao().getByTypeList(LivingMemory.TYPE).mapNotNull { LivingMemory.decode(it.id, it.value) }
            LivingMemory.dated(facts, zone, today).map { (fact, day) -> DayBrief.Remembered(fact.text, day, fact.toldAt) } +
                keeper?.datedNotes(today).orEmpty()
        }.getOrNull()

        return DayBrief.Inputs(now, zone, events(dayStart, dayEnd), reminders, signals, promises, rows?.minOfOrNull { it.postedAt }, remembered.orEmpty(),
            signalsReadFailed = granted && rows == null, remindersReadable = allReminders != null,
            notesReadable = notes != null && allReminders != null, rememberedReadable = remembered != null)
    }

    private suspend fun dismissedKeys(): Set<String> = attempt {
        com.unoone.agent.assistant.DigestPolicy.decodeAlertState(db.assistantRuntimeDao().get()?.digestStateJson).dismissed.toSet()
    }.getOrDefault(emptySet())

    /**
     * "stop reminding me about the insurance": dismisses the ONE written-down promise that contains every
     * word given. Nothing in notes or reminders is changed. Returns the reply, or null when the sentence is
     * not a dismiss request or matches no promise (then other lanes get it).
     */
    suspend fun dismissPromise(input: String): String? {
        val query = dismissAsk.matchEntire(input.trim().trimEnd('.', '!').replace(Regex("\\s+"), " "))?.groupValues?.get(1)?.trim() ?: return null
        val want = LivingMemory.words(query); if (want.isEmpty()) return null
        val reminders = attempt { db.localReminderDao().snapshot().filter { it.state !in setOf("DONE", "CANCELLED") }.map { it.title } }.getOrNull() ?: return null
        val notes = attempt { db.noteDao().recent(50).map { it.title to it.content } }.getOrNull() ?: return null
        val dismissed = dismissedKeys()
        val hits = CommitmentDetector.resurface(notes = notes, memories = emptyList(), reminderTitles = reminders, max = 12)
            .filter { com.unoone.agent.assistant.AssistantSweepEngine.commitmentKey(it.text) !in dismissed }
            .filter { c -> LivingMemory.words(c.text).let { have -> want.all { w -> have.any { LivingMemory.sameWord(w, it) } } } }
        return when {
            hits.isEmpty() -> null
            hits.size > 1 -> "More than one promise matches. Say it with more of its words:\n" + hits.joinToString("\n") { "• \"${it.text}\"" }
            else -> if (com.unoone.agent.assistant.AssistantSweepEngine.dismissCommitment(db, hits.single().text))
                "Dismissed. I won't bring up \"${hits.single().text}\" again. Your note itself is unchanged."
            else "I can't dismiss it yet: the assistant has not done its first check on this phone. Try again in a few minutes."
        }
    }
    private val dismissAsk = Regex("(?i)^(?:please\\s+)?(?:stop\\s+reminding\\s+me\\s+(?:about|of)|dismiss\\s+(?:the\\s+)?(?:promise|commitment)\\s+(?:about|to)|don'?t\\s+remind\\s+me\\s+(?:about|of))\\s+(.+)$")

    /** null = permission missing or the read failed: availability unknown, never "free". */
    /** 2026-12-22 daily-lane audit item 3: the 2-hour self-digest reads the same device
     *  calendar lane; make the read public so the digest can say what is on next without a
     *  second calendar implementation. */
    fun eventsIn(start: Long, end: Long): List<DayBrief.Event>? = events(start, end)

    private fun events(start: Long, end: Long): List<DayBrief.Event>? {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) return null
        return try {
            val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().apply {
                ContentUris.appendId(this, start); ContentUris.appendId(this, end)
            }.build()
            val projection = arrayOf(CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN,
                CalendarContract.Instances.END, CalendarContract.Instances.ALL_DAY)
            val out = mutableListOf<DayBrief.Event>()
            (context.contentResolver.query(uri, projection, null, null, "begin ASC") ?: return null).use {
                while (it.moveToNext() && out.size < 50) {
                    if (it.isNull(1) || it.isNull(2)) continue
                    out += DayBrief.Event(it.getString(0).orEmpty().take(120).ifBlank { "(Untitled event)" },
                        it.getLong(1), it.getLong(2), it.getInt(3) == 1)
                }
            }
            out
        } catch (_: Exception) { null }
    }

    companion object {
        /** What the owner can do about a phone that holds reminders back (Xiaomi and others do). */
        const val LATE_HELP = "If this keeps happening, the phone is holding UnoOne back: in the phone's Settings → Apps → UnoOne, turn on Autostart and set Battery saver to \"No restrictions\"."
        const val SIGNAL_LIMIT = 200
        const val OVERDUE_WINDOW_MS = 7L * 24 * 60 * 60 * 1000
    }
}
