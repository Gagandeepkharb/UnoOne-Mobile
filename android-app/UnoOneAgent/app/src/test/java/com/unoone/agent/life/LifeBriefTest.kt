package com.unoone.agent.life

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/** "Your day" (the one-hour promise): dates, bills, people waiting, and the honest brief. */
class LifeBriefTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private val monday = LocalDate.of(2026, 11, 16)
    private fun ms(day: LocalDate, h: Int, m: Int = 0) = ZonedDateTime.of(day.year, day.monthValue, day.dayOfMonth, h, m, 0, 0, zone).toInstant().toEpochMilli()
    private val now = ms(monday, 14, 45)
    private fun sig(app: String, title: String, text: String, at: Long = ms(monday, 9, 14)) = LifeFacts.Signal(app, title, text, at)
    private val gmail = "com.google.android.gm"; private val wa = "com.whatsapp"; private val sms = "com.google.android.apps.messaging"

    // ---------------- dates ----------------

    @Test fun `dates people and billers write are read exactly`() {
        fun d(s: String) = LifeDates.findAll(s, monday).firstOrNull()?.date
        assertEquals(LocalDate.of(2026, 11, 18), d("due on 18 Nov"))
        assertEquals(LocalDate.of(2026, 11, 18), d("18th November 2026"))
        assertEquals(LocalDate.of(2026, 11, 18), d("18/11/2026")); assertEquals(LocalDate.of(2026, 11, 18), d("18-11-26"))
        assertEquals(LocalDate.of(2026, 11, 18), d("Nov 18")); assertEquals(LocalDate.of(2026, 11, 18), d("18Nov"))
        assertEquals(monday, d("today")); assertEquals(monday.plusDays(1), d("tomorrow")); assertEquals(monday.plusDays(2), d("day after tomorrow"))
        assertEquals(LocalDate.of(2026, 11, 20), d("Friday")); assertEquals(monday, d("Monday")); assertEquals(monday.plusWeeks(1), d("next Monday"))
        assertEquals(monday, d("aaj"))
        // year rollover: "5 Jan" seen in mid-November is next January, "10 Nov" is last week
        assertEquals(LocalDate.of(2027, 1, 5), d("5 Jan")); assertEquals(LocalDate.of(2026, 11, 10), d("10 Nov"))
        // not dates
        for (s in listOf("2 marathi films", "call me", "order 4821", "32/13/2026", "30 Feb 2026", "version 1.2.3"))
            assertNull(s, d(s))
    }

    @Test fun `a due date needs a due word - a date merely mentioned is not one`() {
        assertEquals(LocalDate.of(2026, 11, 18), LifeDates.dueDate("Your bill of Rs 1,840 is due on 18 Nov", monday)?.date)
        assertEquals(monday.plusDays(1), LifeDates.dueDate("EMI due tomorrow", monday)?.date)
        assertEquals(LocalDate.of(2026, 11, 20), LifeDates.dueDate("Pay by Friday to avoid late fee", monday)?.date)
        assertEquals(LocalDate.of(2026, 11, 30), LifeDates.dueDate("last date 30/11/2026", monday)?.date)
        assertNull(LifeDates.dueDate("Bill generated on 12 Nov for Rs 1,840", monday))
        assertNull(LifeDates.dueDate("Statement dated 12 Nov", monday))
    }

    // ---------------- bills ----------------

    @Test fun `bills are found with amount, due date and where they came from`() {
        val bills = LifeFacts.bills(listOf(
            sig(gmail, "BESCOM", "Your electricity bill of Rs 1,840 is due on 18 Nov. Pay now to avoid disconnection."),
            sig(sms, "AD-HDFCBK", "Credit card statement: total amount due Rs. 12,450.50, pay by 25 Nov 2026", ms(monday.minusDays(2), 18, 2)),
            sig(sms, "AD-AIRTEL", "Your postpaid bill is Rs 599. Due date 10 Nov", ms(monday.minusDays(8), 10)),
            sig(wa, "Landlord", "Rent of ₹18000 is due today please", ms(monday, 8)),
        ), zone)
        assertEquals(listOf("Mobile bill (AD-AIRTEL)", "Rent (Landlord)", "Electricity bill (BESCOM)", "Credit card bill (AD-HDFCBK)"), bills.map { it.name })
        assertEquals(listOf("₹599", "₹18000", "₹1,840", "₹12,450.50"), bills.map { it.amount })
        assertEquals(listOf(LocalDate.of(2026, 11, 10), monday, LocalDate.of(2026, 11, 18), LocalDate.of(2026, 11, 25)), bills.map { it.due })
        assertEquals(listOf("Messages", "WhatsApp", "Gmail", "Messages"), bills.map { it.source.label })
    }

    @Test fun `receipts, transaction alerts and chatter are not bills`() {
        val none = LifeFacts.bills(listOf(
            sig(sms, "AD-SBIINB", "Rs 4,500.00 debited from a/c •••• on 16Nov"),
            sig(gmail, "BESCOM", "Thank you for your payment of Rs 1,840"),
            sig(wa, "Amma", "did you pay the bill?"),
            sig(gmail, "Newsletter", "Invoice your clients faster with our app"),
            sig(wa, "Rahul", "lunch tomorrow?"),
        ), zone)
        assertTrue(none.toString(), none.isEmpty())
    }

    @Test fun `a later payment receipt from the same sender closes the bill`() {
        val open = listOf(sig(gmail, "BESCOM", "Your electricity bill of Rs 1,840 is due on 18 Nov", ms(monday.minusDays(1), 9)))
        assertEquals(1, LifeFacts.bills(open, zone).size)
        val paid = open + sig(gmail, "BESCOM", "Payment received. Thank you for your payment of Rs 1,840", ms(monday, 8))
        assertTrue(LifeFacts.bills(paid, zone).isEmpty())
        // a receipt from someone else closes nothing
        assertEquals(1, LifeFacts.bills(open + sig(gmail, "Airtel", "Payment successful Rs 599", ms(monday, 8)), zone).size)
        // a reminder for the same bill replaces the older copy instead of doubling it
        assertEquals(1, LifeFacts.bills(open + sig(gmail, "BESCOM", "Reminder: electricity bill of Rs 1,840 is due on 18 Nov", ms(monday, 8)), zone).size)
    }

    // ---------------- people waiting ----------------

    @Test fun `the latest question or request per person within two days`() {
        val asks = LifeFacts.asks(listOf(
            sig(wa, "Amma", "call me when free", ms(monday, 9, 2)),
            sig(wa, "Rahul", "ok", ms(monday, 11)), sig(wa, "Rahul", "are you coming on Friday?", ms(monday, 10)),
            sig(wa, "Priya", "can you send me the invoice", ms(monday, 12)),
            sig(wa, "Old Friend", "how are you?", ms(monday.minusDays(5), 9)),
            sig(gmail, "Boss", "please reply?", ms(monday, 12)),
        ), now)
        // Rahul's LATEST message is "ok" — no longer a pending question; mail is not this lane; old chats age out.
        assertEquals(listOf("Priya", "Amma"), asks.map { it.from })
    }

    // ---------------- the brief ----------------

    private fun inputs(signals: List<LifeFacts.Signal>? = emptyList(), events: List<DayBrief.Event>? = emptyList(),
                       reminders: List<DayBrief.Reminder> = emptyList(), promises: List<DayBrief.Promise> = emptyList()) =
        DayBrief.Inputs(now, zone, events, reminders, signals, promises, signals?.minOfOrNull { it.at })

    @Test fun `a full day reads like a person wrote it and every line names its source`() {
        val brief = DayBrief.compose(DayBrief.Kind.DAY, inputs(
            signals = listOf(sig(gmail, "BESCOM", "Your electricity bill of Rs 1,840 is due on 17 Nov"),
                sig(wa, "Amma", "call me when free", ms(monday, 9, 2))),
            events = listOf(DayBrief.Event("Team sync", ms(monday, 16, 30), ms(monday, 17), false)),
            reminders = listOf(DayBrief.Reminder("call the plumber", ms(monday, 17))),
            promises = listOf(DayBrief.Promise("renew the insurance policy this week", "a note 'Errands'"))))
        val expected = """
            Your day — Monday, 16 November

            Today
            • 4:30 PM – 5:00 PM  Team sync  (calendar)
            • Reminder: call the plumber — due 5:00 PM

            Bills
            • Electricity bill (BESCOM) — ₹1,840 — due tomorrow  (Gmail, today 9:14 AM)

            Promises you wrote down
            • "renew the insurance policy this week"  (a note 'Errands'; no reminder set)

            May need a reply
            • Amma: "call me when free"  (WhatsApp, today 9:02 AM)
              UnoOne sees what arrived, not what you sent — you may have replied already.
              Say "reply to Amma saying …" and I'll prepare it for you to send.

            Based on: the newest 2 notifications this phone captured (since today 9:02 AM), your notes, your reminders, your calendar. A bill or message that never showed a notification is not included. Nothing was sent or changed.
        """.trimIndent()
        assertEquals(expected, brief.text)
        assertEquals("Here's your day. You have 2 things on today, first Team sync at 4:30 PM. 1 bill needs attention: " +
            "Electricity bill (BESCOM), 1,840 rupees, due tomorrow. You wrote down 1 promise without a reminder. " +
            "1 person may be waiting for a reply: Amma. The full brief is on screen.", brief.spoken)
        assertEquals(5, brief.lines)
        for (dev in listOf("null", "LocalDate", "T0", "+05:30", "com.", "epoch")) assertFalse(dev, brief.text.contains(dev))
    }

    @Test fun `an empty day is said plainly - nothing invented`() {
        val brief = DayBrief.compose(DayBrief.Kind.DAY, inputs())
        assertTrue(brief.text.contains("Nothing more on your calendar or reminders for today."))
        assertTrue(brief.text.contains("None seen in the notifications this phone captured."))
        assertTrue(brief.text.contains("None found in your notes without a reminder."))
        assertTrue(brief.text.contains("No recent question or request seen in your chats."))
        assertEquals(0, brief.lines)
        assertEquals("Here's your day. Nothing more is on your calendar or reminders today. The full brief is on screen.", brief.spoken)
    }

    @Test fun `a source UnoOne cannot read is UNKNOWN - never shown as nothing to do`() {
        val brief = DayBrief.compose(DayBrief.Kind.DAY, inputs(signals = null, events = null))
        assertTrue(brief.text.contains("UnoOne could not read your calendar (no permission, or the read failed), so events are unknown — not \"free\"."))
        assertTrue(brief.text.contains("UnoOne has no notification access, so it cannot see bills"))
        assertFalse(brief.text.contains("Nothing more on your calendar"))
        assertFalse(brief.text.contains("None seen in the notifications"))
        assertTrue(brief.text.contains("no notifications (access is off)")); assertTrue(brief.text.contains("no calendar (it could not be read)"))
        assertTrue(brief.spoken, brief.spoken.contains("I can't see your calendar.")); assertTrue(brief.spoken.contains("I can't see bills or messages because notification access is off."))
    }

    @Test fun `overdue and far dates are worded the way a person would`() {
        assertEquals("overdue since 10 Nov", DayBrief.dueLabel(LocalDate.of(2026, 11, 10), monday))
        assertEquals("due today", DayBrief.dueLabel(monday, monday)); assertEquals("due tomorrow", DayBrief.dueLabel(monday.plusDays(1), monday))
        assertEquals("due Friday", DayBrief.dueLabel(LocalDate.of(2026, 11, 20), monday))
        assertEquals("due 28 Nov", DayBrief.dueLabel(LocalDate.of(2026, 11, 28), monday)); assertEquals("no due date seen", DayBrief.dueLabel(null, monday))
        assertEquals("yesterday 6:02 PM", DayBrief.whenLabel(ms(monday.minusDays(1), 18, 2), now, zone))
        assertEquals("Sat 4:10 PM", DayBrief.whenLabel(ms(monday.minusDays(2), 16, 10), now, zone))
        assertEquals("3 Nov", DayBrief.whenLabel(ms(LocalDate.of(2026, 11, 3), 9), now, zone))
    }

    @Test fun `single topic asks answer just that topic`() {
        val signals = listOf(sig(gmail, "BESCOM", "Your electricity bill of Rs 1,840 is due on 17 Nov"), sig(wa, "Amma", "call me?", ms(monday, 9, 2)))
        val bills = DayBrief.compose(DayBrief.Kind.BILLS, inputs(signals))
        assertTrue(bills.text.startsWith("Bills UnoOne has seen\n\n• Electricity bill (BESCOM) — ₹1,840 — due tomorrow"))
        assertFalse(bills.text.contains("Amma")); assertFalse(bills.text.contains("Today"))
        val waiting = DayBrief.compose(DayBrief.Kind.WAITING, inputs(signals))
        assertTrue(waiting.text.contains("• Amma: \"call me?\"")); assertFalse(waiting.text.contains("BESCOM"))
        assertEquals("I found no promises in your notes without a reminder.", DayBrief.compose(DayBrief.Kind.PROMISES, inputs()).spoken)
        assertEquals("I can't see bills or messages because notification access is off.", DayBrief.compose(DayBrief.Kind.BILLS, inputs(signals = null)).spoken)
    }

    @Test fun `long lists are capped and say how many more`() {
        val many = (1..8).map { sig(gmail, "Biller $it", "Invoice of Rs ${it}00 is due on ${10 + it} Nov", ms(monday, 9, it)) }
        val text = DayBrief.compose(DayBrief.Kind.BILLS, inputs(many)).text
        assertEquals(5, Regex("• Invoice").findAll(text).count())
        assertTrue(text.contains("…and 3 more"))
    }

    // ---------------- which sentences ask for it ----------------

    @Test fun `only a whole sentence that asks for the brief routes here`() {
        for (s in listOf("what's my day", "What does my day look like?", "morning briefing", "brief me", "organize my day", "plan my day",
            "what do I have today", "what's my schedule today", "how does my day look", "what's my day please", "what needs my attention", "catch me up", "what am I forgetting", "aaj kya karna hai", "please give me my briefing"))
            assertEquals(s, DayBrief.Kind.DAY, MyDayIntent.match(s))
        for (s in listOf("what do I owe", "any bills", "what bills are due?", "pending bills", "show me my bills", "what are my bills", "do I have any bills due", "what bills do I have"))
            assertEquals(s, DayBrief.Kind.BILLS, MyDayIntent.match(s))
        for (s in listOf("what did I promise", "what have I promised", "my promises")) assertEquals(s, DayBrief.Kind.PROMISES, MyDayIntent.match(s))
        for (s in listOf("who is waiting on me", "who needs a reply", "who do I need to reply to", "who is waiting for my reply")) assertEquals(s, DayBrief.Kind.WAITING, MyDayIntent.match(s))
        for (s in listOf("what does morning briefing mean?", "create a note about my day", "pay my bills", "what do I owe Rahul for lunch",
            "summarize this: organize my day and send it", "open my day planner app", "what did I promise Rahul", "bills", "brief", "briefing", "what should i know", "who messaged me", "", "day", "x".repeat(200)))
            assertNull(s, MyDayIntent.match(s))
    }
}
