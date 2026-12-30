package com.unoone.agent.organizer

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput
import com.unoone.agent.UnoOneApplication
import com.unoone.agent.core.runtime.AgentRuntimeGate
import com.unoone.agent.core.runtime.GlobalTaskCancellation
import com.unoone.agent.di.DatabaseProvider
import com.unoone.agent.life.KeeperService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * The owner's answer to a reminder, given on the reminder itself: Done, In 1 hour, or a few typed words.
 * Typed words are read by [answer] only as "done" or as a time — never as a command for UnoOne.
 */
class ReminderActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(ID) ?: return
        val kind = intent.action ?: return
        val typed = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(TEXT)?.toString().orEmpty()
        val app = context.applicationContext
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                if (!AgentRuntimeGate.isEnabled()) { ReminderRuntime.dismiss(app, id); return@launch }
                val db = DatabaseProvider.getDatabase(app)
                val row = db.localReminderDao().get(id)
                // The reminder is gone or finished: take its notification away rather than leave it spinning.
                if (row == null || row.state in setOf("DONE", "CANCELLED")) { ReminderRuntime.dismiss(app, id); return@launch }
                val keeper = (app as? UnoOneApplication)?.keeper ?: KeeperService(app, db)
                val said = when (val read = if (kind == REPLY) answer(typed) else if (kind == DONE) Answer.Done else Answer.Later("1 hour")) {
                    Answer.Done -> keeper.markDone(row)
                    is Answer.Later -> keeper.snoozeRow(row, read.whenText)
                    Answer.Unread -> UNREAD
                }
                // What happened is always said: a short line when it worked, the reminder itself again when it did not.
                if (said.startsWith("Done:") || said.startsWith("I'll remind you again") || said.contains("already marked done")) ReminderRuntime.acknowledge(app, said)
                else if (!ReminderRuntime.post(app, row, GlobalTaskCancellation.generation, note = said)) ReminderRuntime.dismiss(app, id)
            } catch (_: Exception) {
                // The reminder stays as it was; the list in the app shows its true state.
            } finally { pending.finish() }
        }
    }

    sealed interface Answer {
        data object Done : Answer
        data class Later(val whenText: String) : Answer
        data object Unread : Answer
    }

    companion object {
        const val ID = "reminder_id"; const val TEXT = "reminder_answer"
        const val DONE = "com.unoone.agent.reminder.DONE"; const val LATER = "com.unoone.agent.reminder.LATER"; const val REPLY = "com.unoone.agent.reminder.REPLY"
        const val UNREAD = "I could not read that. Answer \"done\", or a time like \"30 minutes\" or \"tomorrow 9\"."
        private val done = Regex("(?i)^(?:ok(?:ay)?[,.! ]+)?(?:done|did\\s+it|i\\s+did\\s+it|finished|completed|yes|ho\\s+gaya|kar\\s+diya|kar\\s+liya)[.! ]*$")
        private val later = Regex("(?i)^(?:snooze|later|not\\s+now|remind\\s+me(?:\\s+again)?|baad\\s+mein)?(?:\\s*(?:for|in|at|by|until|till|to|after))?\\s*(.*?)[.! ]*$")

        /** What a typed answer means. Anything that is not "done" or a readable time is [Answer.Unread] — nothing happens. */
        fun answer(typed: String): Answer {
            val text = typed.trim().take(120)
            if (text.isEmpty()) return Answer.Unread
            if (done.matches(text)) return Answer.Done
            if (Regex("(?i)^(?:snooze|later|not\\s+now|baad\\s+mein)[.! ]*$").matches(text)) return Answer.Later(if (text.startsWith("snooze", true)) "" else "later")
            // The owner's own words are kept whole when they already read as a time ("tomorrow 9", "in 30 minutes").
            val now = java.time.LocalDateTime.now()
            val rest = later.find(text)?.groupValues?.get(1).orEmpty()
            for (candidate in listOf(text, rest, "in $rest")) {
                val read = com.unoone.agent.life.WhenParser.parse(candidate, now) ?: continue
                if (!read.past && !read.unclear && read.rest.length <= 3) return Answer.Later(candidate)
            }
            return Answer.Unread
        }
    }
}
