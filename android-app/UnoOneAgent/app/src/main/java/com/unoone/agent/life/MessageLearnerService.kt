package com.unoone.agent.life

import android.content.Context
import com.unoone.agent.notifications.NotificationIntake
import com.unoone.agent.storage.db.UnoOneDatabase
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.ZoneId

/**
 * Runs [MessageLearner]: reads captured notifications, asks the brain its one closed question
 * per candidate (when a brain is loaded), shows the list, and keeps only what the owner
 * accepts. Returns the reply, or null when the sentence is not for this lane.
 *
 * @param judge asks the loaded brain one YES/NO question; null answer = no usable answer.
 * @param brainLoaded whether a brain is loaded right now.
 */
class MessageLearnerService(
    private val context: Context,
    private val db: UnoOneDatabase,
    private val memory: LivingMemoryService,
    private val judge: suspend (String) -> String?,
    private val brainLoaded: () -> Boolean,
    private val accessGranted: () -> Boolean = { NotificationIntake.isGranted(context) },
) {
    private val lock = Mutex()
    @Volatile private var shown: List<MessageLearner.Candidate> = emptyList()
    private var shownAt = 0L
    /** Candidates the owner skipped: not offered again in this app session. */
    private val skipped = mutableSetOf<String>()

    /** Any other sentence closes the list. */
    fun closeList() { shown = emptyList() }

    suspend fun handle(input: String, now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): String? = lock.withLock {
        val ask = MessageLearner.parse(input)
        val pending = shown.takeIf { it.isNotEmpty() && now - shownAt in 0..PENDING_MS }
        when (ask) {
            null -> { shown = emptyList(); null }      // anything else said in between closes the list
            is MessageLearner.Ask.Suggest -> suggest(now, zone)
            // "remember 1" / "skip" mean something only right after a list was shown.
            is MessageLearner.Ask.Skip -> pending?.let { list ->
                skipped += list.map { key(it) }; shown = emptyList()
                "Skipped. I kept nothing from those messages."
            }
            is MessageLearner.Ask.Keep -> pending?.let { list ->
                val picked = if (ask.numbers.isEmpty()) list else ask.numbers.distinct().mapNotNull { list.getOrNull(it - 1) }
                if (picked.isEmpty()) return@let "I showed ${list.size} message${if (list.size == 1) "" else "s"}. Say \"remember 1\", \"remember all\" or \"skip\"."
                // Kept with the time the message ARRIVED, so "tomorrow" in it means the day after it was sent.
                val results = picked.map { it to memory.keep(MessageLearner.factText(it.from, it.text), saidAt = it.at, now = now) }
                val kept = results.filter { it.second == LivingMemoryService.Kept.KEPT }.map { it.first }
                val had = results.count { it.second == LivingMemoryService.Kept.ALREADY_HAD }
                val refused = results.count { it.second == LivingMemoryService.Kept.REFUSED }
                val full = results.count { it.second == LivingMemoryService.Kept.FULL }
                val left = list.size - picked.size
                skipped += picked.map { key(it) }; shown = emptyList()
                listOfNotNull(
                    if (kept.isEmpty()) "Nothing new was kept." else "Kept ${kept.size}:\n" + kept.joinToString("\n") { "• \"${MessageLearner.factText(it.from, it.text)}\"" },
                    "$had I already had.".takeIf { had > 0 },
                    "$refused not kept: it reads like a code, account or password.".takeIf { refused > 0 },
                    "$full not kept: my memory is full.".takeIf { full > 0 },
                    "The other $left on the list ${if (left == 1) "was" else "were"} not kept; ask again to see ${if (left == 1) "it" else "them"}.".takeIf { left > 0 },
                    kept.firstOrNull()?.let { "To remove one, say \"forget about ${it.from}\"." },
                ).joinToString("\n")
            }
        }
    }

    private fun key(c: MessageLearner.Candidate) = c.from.lowercase() + "|" + c.text.lowercase()

    private suspend fun suggest(now: Long, zone: ZoneId): String {
        shown = emptyList()
        if (!accessGranted()) return "I can't see your messages: notification access is off. Turn it on in Notification intake."
        val rows = attempt { db.notificationEventDao().recent(200) }.getOrNull()
            ?: return "I couldn't read your captured notifications just now. Nothing was changed; please ask again."
        val known = attempt { memory.facts().filter { it.status == LivingMemory.Status.ACTIVE }.map { it.text.lowercase() }.toSet() }.getOrDefault(emptySet())
        val personal = LifeFacts.personalMessages(includeMail = true, signals = rows.map { LifeFacts.Signal(it.packageName, it.title, it.text, it.postedAt) })
        val today = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val candidates = MessageLearner.candidates(personal, now, today, known).filter { key(it) !in skipped }
        val useBrain = brainLoaded()
        // If the brain is loaded but gives no usable answer to any question, say so and fall back to the rule — never "nothing".
        val answers = if (useBrain) candidates.map { c -> attempt { judge(MessageLearner.question(c.text)) }.getOrNull() } else emptyList()
        // "Answered" means at least one reply was a recognisable YES or NO — a brain that rambles counts as not used.
        val brainAnswered = useBrain && (candidates.isEmpty() || answers.any { MessageLearner.saidYes(it) || it?.trim()?.uppercase()?.startsWith("NO") == true })
        val picked = if (brainAnswered) candidates.filterIndexed { i, _ -> MessageLearner.saidYes(answers[i]) } else candidates.filter { it.namesADay && it.via != "Gmail" }
        shown = picked.take(MAX_SHOWN); shownAt = now
        android.util.Log.i("UnoOneLearn", "candidates=${candidates.size} suggested=${shown.size} brain=$useBrain answered=$brainAnswered")
        return MessageLearner.listReply(shown, brainAnswered) { DayBrief.whenLabel(it, now, zone) }
    }

    private companion object { const val PENDING_MS = 10 * 60 * 1000L; const val MAX_SHOWN = 5 }
}
