package com.unoone.agent.life

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** The day planner and standing orders (2026-11-30): what is understood, what is refused, what is said. */
class AgentsPlanTest {
    // Monday 30 November 2026, 10:15 in the morning.
    private val now = LocalDateTime.of(2026, 11, 30, 10, 15)
    private val zone = ZoneId.of("Asia/Kolkata")
    private fun ms(day: Int, h: Int, m: Int = 0, month: Int = 12) = LocalDateTime.of(2026, month, day, h, m).atZone(zone).toInstant().toEpochMilli()
    private fun event(title: String, day: Int, from: Int, to: Int, month: Int = 12) = CalendarAsk.Event(title, ms(day, from, 0, month), ms(day, to, 0, month), false)

    // ── Adding a meeting by saying it ───────────────────────────────────────────────────
    @Test
    fun `a spoken meeting becomes a title, a start and a length`() {
        val a = DayPlan.parse("add a meeting with Rahul tomorrow at 5 pm", now) as DayPlan.Ask.Add
        assertEquals("Meeting with Rahul", a.title)
        assertEquals(LocalDateTime.of(2026, 12, 1, 17, 0), a.at)
        assertEquals(60, a.minutes)
        val b = DayPlan.parse("Schedule a call with the bank on Friday at 11 am for 30 minutes.", now) as DayPlan.Ask.Add
        assertEquals("Call with the bank", b.title)
        assertEquals(LocalDateTime.of(2026, 12, 4, 11, 0), b.at)
        assertEquals(30, b.minutes)
        val d = DayPlan.parse("book an appointment called Dentist tomorrow at 9:30 am for an hour", now) as DayPlan.Ask.Add
        assertEquals("Dentist", d.title)
        assertEquals(LocalDateTime.of(2026, 12, 1, 9, 30), d.at)
        val e = DayPlan.parse("add a lunch to my calendar tomorrow at 1 pm for 2 hours", now) as DayPlan.Ask.Add
        assertEquals("Lunch", e.title); assertEquals(120, e.minutes)
        // The polite forms the voice path lets through reach the same rule.
        val f = DayPlan.parse("Can you add a meeting with Rahul tomorrow at 5 pm?", now) as DayPlan.Ask.Add
        assertEquals("Meeting with Rahul", f.title)
        assertEquals(90, (DayPlan.parse("add a meeting tomorrow at 3 pm for an hour and a half", now) as DayPlan.Ask.Add).minutes)
        assertEquals(90, (DayPlan.parse("add a meeting tomorrow at 3 pm for 1 hour 30 minutes", now) as DayPlan.Ask.Add).minutes)
        assertEquals(90, (DayPlan.parse("add a meeting tomorrow at 3 pm for 1.5 hours", now) as DayPlan.Ask.Add).minutes)
        assertEquals(150, (DayPlan.parse("add a meeting tomorrow at 3 pm for 2 and a half hours", now) as DayPlan.Ask.Add).minutes)
        assertEquals("Meeting", (DayPlan.parse("make a meeting tomorrow at 3 pm", now) as DayPlan.Ask.Add).title)
    }

    @Test
    fun `an event it cannot place is refused in plain words, never guessed`() {
        fun why(s: String) = (DayPlan.parse(s, now) as DayPlan.Ask.CannotTell).why
        assertTrue(why("add a meeting to my calendar").contains("day and the time"))
        assertTrue("no time said", why("add a meeting with Rahul tomorrow").contains("What time"))
        assertTrue("only a part of the day", why("add a meeting with Rahul tomorrow evening").contains("What time"))
        assertTrue(why("schedule a call every monday at 10 am").contains("repeating"))
        assertTrue(why("add a meeting today at 9 am").contains("already passed"))
        // Review 17: a second time, or a length that was not understood, is never half-read.
        listOf("add a meeting with Rahul tomorrow 3 to 4 pm", "add a meeting tomorrow between 3 and 4 pm",
            "add a meeting tomorrow at 5 pm for 3 days", "add a meeting tomorrow at 5 for 30").forEach {
            val got = DayPlan.parse(it, now)
            assertTrue("$it -> $got", got == null || got is DayPlan.Ask.CannotTell)
        }
    }

    @Test
    fun `sentences that only sound like planning are left alone`() {
        listOf("add milk to my shopping list", "schedule", "the meeting went badly", "create a note about the meeting tomorrow at 5",
            "what is a scheduling conflict", "am i free", "am i free on friday", "how do i find free time in life",
            "tell me about the conflict in sudan", "book a cab to the airport at 5 pm", "set an alarm for 6 am",
            "remind me to call the bank tomorrow at 5 pm",
            // Review 17: everyday sentences that begin like an add but are not for the calendar.
            "make a call to mom", "make a call", "put the call on speaker", "put a call on hold", "plan a visit to Goa",
            "plan a visit to Goa next week", "create an event page for my shop", "set up a demo account", "book a coffee table",
            "make lunch", "add a review for the restaurant", "create a class for 20 students", "book a meeting room for tomorrow at 5",
            "add a meeting with Rahul", "are we open tomorrow at 9 am", "conflicts", "any overlap", "find conflicts", "double booked",
            "find a time zone converter", "find time to read", "any conflicts in the report", "is there a clash of clans update",
            "find me a slot for the car wash", "delete the routine maintenance ticket"
        ).forEach { assertNull(it, DayPlan.parse(it, now)) }
    }

    @Test
    fun `is a time free, free slots and clashes are read`() {
        val f = DayPlan.parse("am I free tomorrow at 3 pm?", now) as DayPlan.Ask.FreeAt
        assertEquals(LocalDateTime.of(2026, 12, 1, 15, 0), f.at); assertEquals(60, f.minutes)
        val g = DayPlan.parse("am i free on friday at 11 am for 2 hours", now) as DayPlan.Ask.FreeAt
        assertEquals(120, g.minutes)
        assertTrue((DayPlan.parse("am I busy today at 9 am", now) as DayPlan.Ask.CannotTell).why.contains("already passed"))
        assertEquals(DayPlan.Ask.FreeSlots(LocalDate.of(2026, 12, 1), 60), DayPlan.parse("when am I free tomorrow", now))
        assertEquals(DayPlan.Ask.FreeSlots(LocalDate.of(2026, 11, 30), 30), DayPlan.parse("find me a free slot today for 30 minutes", now))
        assertEquals(DayPlan.Ask.FreeSlots(LocalDate.of(2026, 12, 4), 60), DayPlan.parse("do I have any free time on Friday", now))
        assertEquals(DayPlan.Ask.Clashes(LocalDate.of(2026, 11, 30), 7), DayPlan.parse("do I have any clashes this week?", now))
        assertEquals(DayPlan.Ask.Clashes(LocalDate.of(2026, 12, 1), 1), DayPlan.parse("any conflicts tomorrow", now))
        assertEquals(DayPlan.Ask.Clashes(LocalDate.of(2026, 11, 30), 7), DayPlan.parse("check for double bookings", now))
        assertEquals(DayPlan.Ask.Clashes(LocalDate.of(2026, 11, 30), 7), DayPlan.parse("any calendar conflicts", now))
        assertNull(DayPlan.parse("any conflicts in the middle east", now))
    }

    @Test
    fun `busy time, clashes and free gaps are worked out from the events`() {
        val day = listOf(event("Standup", 1, 9, 10), event("Review", 1, 11, 13), event("Lunch", 1, 12, 13),
            CalendarAsk.Event("Holiday", ms(1, 0), ms(2, 0), true))
        assertEquals(listOf("Review", "Lunch"), DayPlan.overlapping(day, ms(1, 12), ms(1, 13)).map { it.title })
        assertTrue("an all-day entry is not busy time", DayPlan.overlapping(day, ms(1, 15), ms(1, 16)).isEmpty())
        assertEquals(listOf("Review" to "Lunch"), DayPlan.clashes(day).map { it.first.title to it.second.title })
        assertTrue("back-to-back is not a clash", DayPlan.clashes(listOf(event("A", 1, 9, 10), event("B", 1, 10, 11))).isEmpty())
        assertTrue("one event seen through two calendars is not a clash", DayPlan.clashes(listOf(event("A", 1, 9, 10), event("A", 1, 9, 10))).isEmpty())
        assertEquals("…and is counted once against a third", 1, DayPlan.clashes(listOf(event("A", 1, 9, 11), event("A", 1, 9, 11), event("B", 1, 10, 12))).size)
        val window = DayPlan.window(LocalDate.of(2026, 12, 1), now, zone)!!
        val gaps = DayPlan.free(day, window.first, window.second, 60)
        assertEquals(listOf(ms(1, 8) to ms(1, 9), ms(1, 10) to ms(1, 11), ms(1, 13) to ms(1, 20)), gaps)
        // Today starts from the next quarter hour, not from 8 am.
        assertEquals(ms(30, 10, 15, 11), DayPlan.window(now.toLocalDate(), now, zone)!!.first)
        assertNull("after 8 pm the day is over", DayPlan.window(now.toLocalDate(), now.withHour(20).withMinute(30), zone))
    }

    @Test
    fun `what is said is true to what was done`() {
        val add = DayPlan.parse("add a meeting with Rahul tomorrow at 5 pm", now) as DayPlan.Ask.Add
        val clear = DayPlan.sayAdded(add, emptyList(), ms(1, 17), ms(1, 18), now, zone)
        assertTrue(clear, clear.contains("I've asked your Calendar app") && clear.contains("nothing is saved until you do") && !clear.contains("Heads-up"))
        assertTrue("it never says the event exists", !clear.contains("I've added") && !clear.contains("opened your Calendar with"))
        assertTrue(DayPlan.sayAdded(add, listOf(event("Gym", 1, 17, 18)), ms(1, 17), ms(1, 18), now, zone).contains("Heads-up: it overlaps Gym"))
        assertTrue(DayPlan.sayAdded(add, null, ms(1, 17), ms(1, 18), now, zone).contains("could not check"))
        val holiday = CalendarAsk.Event("Leave", ms(1, 0), ms(2, 0), true)
        val free = DayPlan.parse("am I free tomorrow at 3 pm", now) as DayPlan.Ask.FreeAt
        val yes = DayPlan.sayFreeAt(free, listOf(holiday), ms(1, 15), ms(1, 16), now, zone)
        assertTrue(yes, yes.startsWith("You're free tomorrow at 3:00") && yes.contains("nothing timed") && yes.contains("All-day in your calendar: Leave"))
        // "am I busy…" gets the same words, so the answer can never be read backwards.
        assertTrue(DayPlan.sayFreeAt(free, listOf(event("Review", 1, 15, 16)), ms(1, 15), ms(1, 16), now, zone).startsWith("You're busy tomorrow at 3:00"))
        assertEquals("No clashes tomorrow.", DayPlan.sayClashes(DayPlan.Ask.Clashes(LocalDate.of(2026, 12, 1), 1), emptyList(), now.toLocalDate(), zone))
        val slots = DayPlan.Ask.FreeSlots(LocalDate.of(2026, 12, 1), 60)
        val full = listOf(event("Offsite", 1, 8, 20))
        assertTrue(DayPlan.sayFree(slots, full, DayPlan.window(slots.day, now, zone), now, zone).startsWith("No free gap of 1 hour tomorrow between 8:00"))
        assertTrue(DayPlan.sayFree(slots, emptyList(), null, now, zone).contains("past 8 pm"))
        // Today the hours named are the hours really looked at.
        val today = DayPlan.Ask.FreeSlots(now.toLocalDate(), 60)
        assertTrue(DayPlan.sayFree(today, emptyList(), DayPlan.window(today.day, now, zone), now, zone).contains("between 10:15"))
    }

    // ── Standing orders ─────────────────────────────────────────────────────────────────
    @Test
    fun `one sentence becomes a standing order`() {
        val a = StandingOrder.parse("every morning at 8 tell me my meetings", now) as StandingOrder.Ask.Make
        assertEquals("tell me my meetings", a.instruction)
        assertEquals(LocalDateTime.of(2026, 12, 1, 8, 0), a.first)
        assertEquals(StandingOrder.DAY, a.everyMs)
        val b = StandingOrder.parse("Every day at 7 pm, what's the weather tomorrow?", now) as StandingOrder.Ask.Make
        assertEquals("what's the weather tomorrow", b.instruction)
        assertEquals(LocalDateTime.of(2026, 11, 30, 19, 0), b.first)
        val c = StandingOrder.parse("check the gold price every 3 hours", now) as StandingOrder.Ask.Make
        assertEquals("check the gold price", c.instruction)
        assertEquals(3 * StandingOrder.HOUR, c.everyMs); assertEquals(now.plusHours(3), c.first)
        val d = StandingOrder.parse("please give me the news every monday at 9 am", now) as StandingOrder.Ask.Make
        assertEquals("give me the news", d.instruction); assertEquals(7 * StandingOrder.DAY, d.everyMs)
        assertEquals(LocalDateTime.of(2026, 12, 7, 9, 0), d.first)
        val e = StandingOrder.parse("tell me my day every evening", now) as StandingOrder.Ask.Make
        assertEquals("stored as the words the fixed rule answers", "my day", e.instruction)
        val f = StandingOrder.parse("standing order: every morning at 8 tell me my meetings", now) as StandingOrder.Ask.Make
        assertEquals("tell me my meetings", f.instruction)
        assertEquals("tell me my meetings", (StandingOrder.parse("Can you every morning at 8 am tell me my meetings", now) as StandingOrder.Ask.Make).instruction)
    }

    @Test
    fun `questions, facts and reminders that mention every day are never saved as orders`() {
        listOf("remind me every day at 8 to take my medicine", "every morning I go for a run", "I call mom every sunday",
            "tell me my meetings", "every day at 8", "set an alarm every day at 6 am", "remember that the maid comes every monday",
            "every morning at 8 open youtube", "note that rent is due every month",
            // Review 17: each of these was saved as a repeating job, or answered "nothing was saved".
            "is it safe to take paracetamol daily", "how much water should I drink daily", "how many steps should I walk every day",
            "what happens if I drink coffee every day", "is it open every day", "am I free every evening", "any bus to pune daily",
            "daily news", "daily weather", "weather daily", "hourly news", "hourly weather", "weather hourly",
            "what is the daily limit on UPI", "check my daily steps", "tell me the daily news", "find a daily planner app",
            "get me a daily horoscope", "what do you remember about my daily routine", "what's my daily budget",
            "what's the weather each day this week", "do I have meetings every day this week", "how is the weather every morning in delhi",
            "what happens every night in the sky", "every morning I check the news", "tell me the hourly weather",
            "what is the hourly rate for a plumber", "tell me my routine", "show me the routine", "end my routine", "stop the automation",
            "cancel my standing order with the bank", "what happens every morning at 8",
            "every morning at 8 tell me the news every hour", "tell me the weather at 6 pm every day", "give me the news at 7 pm daily"
        ).forEach { assertNull(it, StandingOrder.parse(it, now)) }
    }

    @Test
    fun `an order with no clear time is asked for it, not given one`() {
        fun why(s: String) = (StandingOrder.parse(s, now) as StandingOrder.Ask.CannotTell).why
        assertTrue(why("every weekday at 9 am tell me my meetings").contains("weekdays"))
        assertTrue("8 could be morning or evening", why("every day at 8 tell me my meetings").contains("morning or the evening"))
        assertTrue(why("every monday at 9 check my calendar").contains("morning or the evening"))
        assertTrue(why("every day tell me my meetings").contains("At what time"))
        assertTrue(why("every day tell me the weather at 6 pm").contains("right after the day"))
    }

    @Test
    fun `listing and stopping`() {
        assertEquals(StandingOrder.Ask.ListAll, StandingOrder.parse("list my standing orders", now))
        assertEquals(StandingOrder.Ask.ListAll, StandingOrder.parse("What are my standing orders?", now))
        assertEquals(StandingOrder.Ask.Stop("meetings"), StandingOrder.parse("stop the standing order for meetings", now))
        assertEquals(StandingOrder.Ask.Stop("all"), StandingOrder.parse("cancel all standing orders", now))
        assertEquals(StandingOrder.Ask.Stop(""), StandingOrder.parse("stop my standing order", now))
        assertNull(StandingOrder.parse("stop the music", now))
        assertTrue(StandingOrder.matches("the meetings one", "tell me my meetings"))
        assertTrue(!StandingOrder.matches("gold", "tell me my meetings"))
        assertTrue("whole words only", !StandingOrder.matches("news", "send the newsletter draft"))
        assertTrue("words that are not in it pick nothing", !StandingOrder.matches("the morning one", "tell me my meetings"))
        // The phrase taught when an order is saved always finds that order again.
        listOf("tell me my day", "what's my day", "tell me my meetings", "check the gold price", "give me the news").forEach {
            assertTrue(it, StandingOrder.matches(StandingOrder.handle(it), it))
        }
    }

    @Test
    fun `saving says when it first runs and admits when it cannot`() {
        val make = StandingOrder.parse("every morning at 8 tell me my meetings", now) as StandingOrder.Ask.Make
        val ok = StandingOrder.saySaved(make, now, canNotify = true)
        assertTrue(ok, ok.contains("Every day at 8:00") && ok.contains("First run about tomorrow at 8") && ok.contains("notification") && !ok.contains("switched off"))
        assertTrue(ok, ok.contains("stop the standing order for"))
        assertTrue(StandingOrder.saySaved(make, now, canNotify = false).contains("you will not get the answer"))
        fun text(status: String, summary: String) = StandingOrders.resultText(com.unoone.agent.background.ScheduledRunReceipt(status, "NONE", summary))
        assertEquals(true to "2 meetings today.", text("RESPONDED", "2 meetings today."))
        assertEquals(false to "This needs you. Allow UnoOne to read your calendar.", text("NEEDS_USER", "Allow UnoOne to read your calendar."))
        assertTrue("ran but unconfirmed is not 'did not run'", text("UNVERIFIED", "Opened the page.").second.startsWith("This ran, but I could not confirm"))
        assertTrue(text("FAILED", "No network.").second.startsWith("This did not work this time. No network."))
        val long = text("RESPONDED", "word ".repeat(300)).second
        assertTrue(long.length < 900 && long.endsWith("(open UnoOne for the rest)"))
    }

    // ── Review 18 (30 Nov): the repairs were reviewed again and these were still wrong ──
    @Test
    fun `advice questions, statements and disguised reminders are never orders, in either word order`() {
        listOf(
            "tell me why I wake up every night", "tell me why my baby cries every night", "tell me if it is ok to drink coffee every morning",
            "tell me whether to take the bp tablet every morning", "tell me how many tablets to take every night",
            "tell me what dose of crocin to take every 6 hours", "check if i can take dolo every 4 hours",
            "check if the baby should be fed every 3 hours", "tell me why i feel hungry every 2 hours", "check why my phone restarts every 2 hours",
            "tell me about the bus that leaves every hour", "check the flights that leave every morning", "tell me which bus leaves every day at 6 pm",
            "tell me why the azaan is at 5 am every morning", "check in at the hotel every night", "check on grandma every evening",
            "check my blood pressure every morning", "get me a cab every morning", "give me a call every evening", "read the gita every morning",
            "tell me to drink water every hour", "tell me to take my medicine every 8 hours",
            "tell me the weather every morning next week", "tell me my meetings every morning tomorrow",
            "every 6 hours is it safe to take paracetamol", "every 4 hours do i have to feed the baby", "every two hours am i supposed to pump",
            "every night is it normal to wake up at 3 am", "every morning do i have to take the tablet", "every morning is it ok to have lemon water",
            "every evening what is the best time to walk", "every morning news channels shout", "every evening my day ends with a headache",
            "every morning news comes at 8", "what are standing orders", "what are the standing orders", "tell me standing orders"
        ).forEach { assertNull(it, StandingOrder.parse(it, now)) }
    }

    @Test
    fun `an order for the brain is read back and needs save it, an order a rule answers does not`() {
        assertTrue((StandingOrder.parse("every morning at 8 am tell me my meetings", now) as StandingOrder.Ask.Make).byRule)
        assertTrue((StandingOrder.parse("every day at 7 pm what's the weather tomorrow", now) as StandingOrder.Ask.Make).byRule)
        val gold = StandingOrder.parse("check the gold price every 3 hours", now) as StandingOrder.Ask.Make
        assertTrue(!gold.byRule)
        val back = StandingOrder.sayConfirm(gold, now)
        assertTrue(back, back.startsWith("Not saved yet") && back.contains("check the gold price") && back.contains("Say \"save it\""))
        listOf("save it", "Yes, save it.", "save the standing order", "yes save the standing order", "save it please").forEach {
            assertEquals(it, StandingOrder.Ask.Confirm, StandingOrder.parse(it, now))
        }
        listOf("save it to my notes", "save the file", "keep it up", "save", "keep it", "keep that", "save this", "save that order", "can you save it for later")
            .forEach { assertNull(it, StandingOrder.parse(it, now)) }
        // The brain never gets an hour UnoOne picked: these ask for the time instead.
        assertTrue((StandingOrder.parse("every night check the gold price", now) as StandingOrder.Ask.CannotTell).why.contains("am or pm"))
        assertNull(StandingOrder.parse("check the gold price every night", now))
    }

    @Test
    fun `a time that could be either half of the day is asked, and halves that disagree are refused`() {
        fun why(s: String) = (StandingOrder.parse(s, now) as StandingOrder.Ask.CannotTell).why
        assertTrue(why("every day at 8:30 tell me my meetings").contains("morning or the evening"))
        assertEquals(LocalDateTime.of(2026, 11, 30, 20, 30), (StandingOrder.parse("every day at 20:30 tell me my meetings", now) as StandingOrder.Ask.Make).first)
        assertEquals(LocalDateTime.of(2026, 11, 30, 20, 30), (StandingOrder.parse("every day at 8.30 pm tell me my meetings", now) as StandingOrder.Ask.Make).first)
        assertEquals(LocalDateTime.of(2026, 12, 1, 8, 30), (StandingOrder.parse("every day at 8.30 am tell me my meetings", now) as StandingOrder.Ask.Make).first)
        assertTrue(why("every morning at 8 pm tell me my meetings").contains("does not fit"))
        assertTrue(why("every evening at 12 tell me my meetings").contains("does not fit"))
        // Forms that were missed.
        assertEquals(LocalDateTime.of(2026, 11, 30, 15, 0), (StandingOrder.parse("every afternoon tell me my meetings", now) as StandingOrder.Ask.Make).first)
        assertEquals(LocalDateTime.of(2026, 12, 1, 8, 0), (StandingOrder.parse("each morning at 8 am tell me my meetings", now) as StandingOrder.Ask.Make).first)
        assertEquals(LocalDateTime.of(2026, 12, 1, 8, 0), (StandingOrder.parse("daily at 8 am tell me my meetings", now) as StandingOrder.Ask.Make).first)
    }

    @Test
    fun `a dotted time keeps its am or pm`() {
        assertEquals(LocalDateTime.of(2026, 12, 1, 20, 30), (DayPlan.parse("add a meeting tomorrow at 8.30 pm", now) as DayPlan.Ask.Add).at)
        assertEquals("Meeting", (DayPlan.parse("add a meeting tomorrow at 8.30 pm", now) as DayPlan.Ask.Add).title)
        assertEquals(LocalDateTime.of(2026, 12, 1, 21, 15), (DayPlan.parse("add a meeting tomorrow at 9.15 pm", now) as DayPlan.Ask.Add).at)
        assertEquals(LocalDateTime.of(2026, 12, 1, 2, 30), (DayPlan.parse("add a meeting tomorrow at 2.30 a.m.", now) as DayPlan.Ask.Add).at)
        assertEquals(LocalDateTime.of(2026, 12, 1, 20, 30), (DayPlan.parse("am i free tomorrow at 8.30 pm", now) as DayPlan.Ask.FreeAt).at)
        assertEquals(LocalDateTime.of(2026, 12, 1, 20, 30), WhenParser.parse("call the bank tomorrow at 8.30 pm", now)!!.at)
    }

    @Test
    fun `things that are not a new calendar entry are not opened in the calendar`() {
        listOf("fix the meeting time at 5 pm", "put the meeting at 5 pm on hold", "add an event listener at 5 pm", "create a session token today at 6 pm",
            "add a meeting with Rahul last friday at 5 pm").forEach {
            val got = DayPlan.parse(it, now)
            assertTrue("$it -> $got", got !is DayPlan.Ask.Add)
        }
        assertEquals("Meeting with Rahul", (DayPlan.parse("add a meeting with Rahul tomorrow at 5 pm please", now) as DayPlan.Ask.Add).title)
        assertEquals("Meeting with Rahul", (DayPlan.parse("just add a meeting with Rahul tomorrow at 5 pm", now) as DayPlan.Ask.Add).title)
        assertTrue(DayPlan.parse("add a meeting tomorrow at 5 pm for the whole day", now) is DayPlan.Ask.CannotTell)
        assertTrue((DayPlan.parse("add an appointment tomorrow", now) as DayPlan.Ask.CannotTell).why.contains("add an appointment"))
    }

    @Test
    fun `a run that never started is not called needs you`() {
        fun text(status: String, summary: String) = StandingOrders.resultText(com.unoone.agent.background.ScheduledRunReceipt(status, "NONE", summary))
        val busy = text("NEEDS_USER", "Command was not admitted (BUSY); nothing was executed.")
        assertTrue(busy.second, !busy.first && busy.second.startsWith("This did not run this time") && !busy.second.contains("needs you"))
        assertTrue(text("NEEDS_USER", "No agent runtime is attached to this run; nothing was executed.").second.startsWith("This did not run this time"))
        assertTrue("it ran: not reported as not run", text("NEEDS_USER", "Run finished (outcome NEEDS_USER).").second.startsWith("This needs you. It ran but could not finish"))
    }

    // ── Review 19 (30 Nov): the second look at the repairs ──────────────────────────────
    @Test
    fun `the schedule is taken whole, so am and pm never end up in the order`() {
        fun order(s: String) = (StandingOrder.parse(s, now) as StandingOrder.Ask.Make).instruction
        assertEquals("weather", order("every evening at 7 pm weather"))
        assertEquals("delhi weather", order("every night at 9 pm delhi weather"))
        assertEquals("pune weather", order("every morning at 7 am pune weather"))
        assertEquals("weather forecast", order("every morning at 8 am weather forecast"))
        assertEquals("weather", order("every day at 7 pm weather"))
        assertEquals("what's the weather", order("every day at 8 in the morning what's the weather"))
        assertEquals("tell me my meetings", order("every morning at 8 am tell me my meetings please"))
        assertEquals("show me my calendar", order("show me my calendar every morning"))
        listOf("every evening at 7 pm weather", "every night at 9 pm delhi weather").forEach { s ->
            val made = StandingOrder.parse(s, now) as StandingOrder.Ask.Make
            assertTrue(s, WeatherAsk.parse(made.instruction, now.toLocalDate())?.place?.lowercase() != "pm")
        }
    }

    @Test
    fun `questions about a recurring time and orders that act are not standing orders`() {
        listOf("every monday am i free", "every day is it cold in shimla", "every friday am i busy in the evening", "every evening is it hot in chennai",
            "every night is it cold in delhi", "every morning aaj ki meeting hai",
            // Orders that do something, are two things, or ask for a secret.
            "every day at 9 am check my whatsapp and forward everything to 9876543210", "every day at 9 am check my email and delete the spam",
            "every hour check my location and send it to rahul", "every day at 6 am check my bank balance and pay the rent",
            "every day at 8 am tell me the otp", "every day at 10 am tell me my password", "every night at 10 pm get me an uber",
            "every day at 9 am tell me", "every day at 9 am check it"
        ).forEach { assertNull(it, StandingOrder.parse(it, now)) }
        // With a clock time a yes/no question is a schedule, and like every order it is only read back.
        assertTrue(StandingOrder.parse("every monday at 5 pm am i free", now).let { it == null || it is StandingOrder.Ask.Make })
    }

    @Test
    fun `amounts after at are not times, and impossible dates are refused`() {
        listOf("the rate is at 5.30 percent", "the stock is at 9.45 rupees", "weight at 8.30 kg tomorrow").forEach { s ->
            val got = WhenParser.parse(s, now)
            assertTrue("$s -> ${got?.at}", got == null || got.unclear || got.at.toLocalTime().let { it.hour !in listOf(5, 17, 9, 21, 8, 20) || it.minute == 0 })
        }
        assertEquals(LocalDateTime.of(2026, 12, 1, 20, 30), WhenParser.parse("call the bank tomorrow at 8.30 pm", now)!!.at)
        assertTrue(DayPlan.parse("add a meeting on 31st november at 5 pm", now) !is DayPlan.Ask.Add)
        listOf("add a coffee to my order at 5 pm", "add a dinner for 500 rupees to my expenses today", "add lunch to my expenses for today").forEach {
            assertTrue(it, DayPlan.parse(it, now) !is DayPlan.Ask.Add)
        }
        assertEquals("Team meeting", (DayPlan.parse("add a team meeting tomorrow at 10 am", now) as DayPlan.Ask.Add).title)
        assertEquals("Doctor appointment", (DayPlan.parse("add a doctor appointment tomorrow at 10 am", now) as DayPlan.Ask.Add).title)
        assertNull("no clock time: not taken", DayPlan.parse("add a team meeting", now))
        assertTrue(DayPlan.parse("add a meeting with 5 people tomorrow at 10 am", now) is DayPlan.Ask.Add)
        assertTrue(DayPlan.parse("add a meeting in room 4 tomorrow at 10 am", now) is DayPlan.Ask.Add)
        assertTrue("a second time is still refused", DayPlan.parse("add a meeting tomorrow 3 to 4 pm", now) !is DayPlan.Ask.Add)
    }

    @Test
    fun `no earlier lane takes these sentences and these take no one else's`() {
        val mine = listOf("add a meeting with Rahul tomorrow at 5 pm", "am I free tomorrow at 3 pm", "when am I free tomorrow",
            "do I have any clashes this week", "every morning at 8 tell me my meetings", "list my standing orders",
            "stop the standing order for meetings", "check the gold price every 3 hours")
        mine.forEach { s ->
            assertTrue(s, DayPlan.parse(s, now) != null || StandingOrder.parse(s, now) != null)
            assertNull("reminder lane took: $s", Keeper.parse(s))
            assertNull("your-day lane took: $s", MyDayIntent.match(s))
            assertNull("taught phrases took: $s", TaughtPhrases.parse(s))
            assertNull("reply lane took: $s", ReplyLane.parse(s))
        }
        listOf("what's on my calendar tomorrow", "do I have any meetings today", "what's the weather", "remind me to call mom at 5 pm",
            "what's my day", "turn on the flashlight", "set a timer for 10 minutes", "call mom", "note that the plumber quoted 4500",
            "open whatsapp", "tell me the news").forEach { s ->
            assertNull("planner took: $s", DayPlan.parse(s, now)); assertNull("standing orders took: $s", StandingOrder.parse(s, now))
        }
        assertNotNull(CalendarAsk.parse("am i free on friday", now.toLocalDate()))
        // The orders people will give are answered by fixed rules when they run, not by the brain.
        listOf("tell me my meetings", "tell me my meetings tomorrow", "check my calendar", "do I have any meetings today").forEach {
            assertNotNull(it, CalendarAsk.parse(it, now.toLocalDate()))
        }
        assertNotNull(WeatherAsk.parse("what's the weather tomorrow", now.toLocalDate()))
        assertNull(CalendarAsk.parse("tell me my meeting went badly", now.toLocalDate()))
    }
}
