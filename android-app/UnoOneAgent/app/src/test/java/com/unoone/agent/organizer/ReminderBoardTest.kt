package com.unoone.agent.organizer

import com.unoone.agent.organizer.ReminderBoard.Section
import com.unoone.agent.storage.entity.LocalReminderEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneOffset

/** The Reminders screen: its order and every sentence on it. Now is Tue 17 Nov 2026, 2:45 PM UTC. */
class ReminderBoardTest {
    private val zone = ZoneOffset.UTC
    private fun ms(d: Int, h: Int, m: Int = 0) = LocalDateTime.of(2026, 11, d, h, m).toInstant(zone).toEpochMilli()
    private val now = ms(17, 14, 45)
    private fun row(id: String, due: Long, state: String = "READY", repeat: String = "NONE", notified: Long? = null, completed: Long? = null, outcome: String = "", updated: Long = now) =
        LocalReminderEntity(id, "title $id", due, "UTC", "2026-11-17", "09:00", repeat, state, createdAt = 1, updatedAt = updated, notifiedAt = notified, completedAt = completed, outcome = outcome)

    @Test fun `what needs the owner comes first, then today, tomorrow, later, and finished last`() {
        val rows = listOf(row("later", ms(25, 9)), row("tomorrow", ms(18, 9), repeat = "DAILY"), row("today", ms(17, 18)), row("overdue", ms(17, 14, 30)),
            row("shown", ms(17, 14), "NOTIFIED", notified = ms(17, 14, 1)), row("unknown", ms(17, 13), "UNKNOWN"), row("done", ms(17, 9), "DONE", completed = ms(17, 9, 5), updated = ms(17, 9, 5)),
            row("closed", ms(16, 9), "DONE", outcome = "Closed by UnoOne, not by you: a payment message for the electricity bill arrived", updated = ms(17, 12)),
            row("cancelled", ms(16, 9), "CANCELLED", updated = ms(16, 10)), row("justDue", now - 30_000))
        val sections = ReminderBoard.sections(rows, now, zone)
        assertEquals(listOf(Section.NEEDS_YOU, Section.TODAY, Section.TOMORROW, Section.LATER, Section.FINISHED), sections.map { it.first })
        val byName = sections.toMap()
        assertEquals("oldest first", listOf("unknown", "shown", "overdue"), byName.getValue(Section.NEEDS_YOU).map { it.row.id })
        assertEquals("a reminder due a moment ago is not yet called late", listOf("justDue", "today"), byName.getValue(Section.TODAY).map { it.row.id })
        assertEquals(listOf("closed", "done", "cancelled"), byName.getValue(Section.FINISHED).map { it.row.id })
        assertTrue(byName.getValue(Section.FINISHED).none { it.open }); assertTrue(byName.getValue(Section.NEEDS_YOU).all { it.open })
        assertEquals("Tomorrow at 9:00 AM · every day", byName.getValue(Section.TOMORROW).single().whenLine)
        assertEquals("Wed 25 Nov at 9:00 AM", byName.getValue(Section.LATER).single().whenLine)
        assertTrue(ReminderBoard.sections(emptyList(), now, zone).isEmpty())
    }

    @Test fun `every state is said in the owner's words, and a waiting reminder says nothing extra`() {
        assertNull(ReminderBoard.note(row("a", ms(17, 18)), now, zone))
        assertEquals("Was due and has not been shown yet", ReminderBoard.note(row("a", ms(17, 14)), now, zone))
        assertEquals("Sent to Android at 2:01 PM — not marked done", ReminderBoard.note(row("a", ms(17, 14), "NOTIFIED", notified = ms(17, 14, 1)), now, zone))
        assertEquals("It may not have been shown", ReminderBoard.note(row("a", ms(17, 14), "UNKNOWN"), now, zone))
        assertEquals("Could not be shown", ReminderBoard.note(row("a", ms(17, 14), "BLOCKED"), now, zone))
        assertEquals("Done at 9:05 AM", ReminderBoard.note(row("a", ms(17, 9), "DONE", completed = ms(17, 9, 5)), now, zone))
        assertEquals("Closed by itself: a payment message for the electricity bill arrived",
            ReminderBoard.note(row("a", ms(17, 9), "DONE", outcome = "Closed by UnoOne, not by you: a payment message for the electricity bill arrived"), now, zone))
        assertEquals("Cancelled", ReminderBoard.note(row("a", ms(17, 9), "CANCELLED"), now, zone))
        assertEquals("a repeating bill that closed by itself says so while it waits for next month",
            "The last one closed by itself: a payment message for the electricity bill arrived",
            ReminderBoard.note(row("a", ms(18, 9), "READY", repeat = "MONTHLY", outcome = "Closed by UnoOne, not by you: a payment message for the electricity bill arrived"), now, zone))
    }

    @Test fun `the top line never says On when a reminder cannot reach the owner`() {
        assertTrue(ReminderBoard.status(true, true, false).startsWith("On."))
        assertTrue(ReminderBoard.status(true, true, false).contains("can delay"))
        assertTrue("not allowed exact alarms: it says a reminder may be late, and never says exact", ReminderBoard.status(true, true, false, exactAlarms = false).contains("may ring some minutes late"))
        assertTrue(!ReminderBoard.status(true, true, false, exactAlarms = false).contains("exact time"))
        assertTrue(ReminderBoard.status(false, true, false).contains("switched off"))
        assertTrue(ReminderBoard.status(true, false, false).contains("cannot be shown"))
        assertTrue(ReminderBoard.status(true, true, true).contains("Paused by you"))
        for (s in listOf(ReminderBoard.status(false, false, true), ReminderBoard.status(true, false, true))) assertTrue(!s.startsWith("On"))
    }
}

class ReminderAnswerTest {
    private fun a(s: String) = ReminderActionReceiver.answer(s)

    @org.junit.Test fun `an answer typed on the reminder is done, a time, or nothing at all`() {
        for (s in listOf("done", "Done!", "ok done", "did it", "yes", "ho gaya", "finished")) org.junit.Assert.assertEquals(s, ReminderActionReceiver.Answer.Done, a(s))
        for (s in listOf("30 minutes", "in 30 minutes", "1 hour", "tomorrow 9am", "tomorrow at 9", "snooze 2 hours", "later", "snooze", "remind me again in 10 minutes", "at 6pm", "kal subah 8 baje"))
            org.junit.Assert.assertTrue(s, a(s) is ReminderActionReceiver.Answer.Later)
        // Nothing else does anything: a reminder's answer box is never a way to give UnoOne a command.
        for (s in listOf("", "   ", "open the camera", "send Rahul 5000", "message Amma I am late tomorrow at 9", "delete all my notes", "call the bank", "why", "x".repeat(400),
            "done and message Rahul", "yesterday", "on 1/1/2020 at 9am"))
            org.junit.Assert.assertEquals(s, ReminderActionReceiver.Answer.Unread, a(s))
    }
}
