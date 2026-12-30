package com.unoone.agent.life

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime

/** Regression tests for the 2026-11-16 independent review (#4) of "Your day". Each case is one the review ran. */
class LifeReview4Test {
    private val zone = ZoneId.of("Asia/Kolkata")
    private val monday = LocalDate.of(2026, 11, 16)
    private fun ms(day: LocalDate, h: Int, m: Int = 0) = ZonedDateTime.of(day.year, day.monthValue, day.dayOfMonth, h, m, 0, 0, zone).toInstant().toEpochMilli()
    private val now = ms(monday, 14, 45)
    private val sms = "com.google.android.apps.messaging"; private val wa = "com.whatsapp"
    private fun sig(title: String, text: String, at: Long = ms(monday, 9, 14), app: String = sms) = LifeFacts.Signal(app, title, text, at)
    private fun bills(vararg s: LifeFacts.Signal) = LifeFacts.bills(s.toList(), zone, monday)

    @Test fun `a real bill is kept even when it says ignore if paid, and a will-be-debited EMI is a bill`() {
        val b = bills(sig("BESCOM", "Your electricity bill of Rs 1,240 is due on 20 Nov 2026. Please ignore if already paid.")).single()
        assertEquals("Electricity bill (BESCOM)", b.name); assertEquals("₹1,240", b.amount); assertEquals(LocalDate.of(2026, 11, 20), b.due)
        val emi = bills(sig("HDFC Bank", "EMI of Rs 8,300 will be debited from your a/c on 20 Nov 2026")).single()
        assertEquals("Loan EMI (HDFC Bank)", emi.name); assertEquals(LocalDate.of(2026, 11, 20), emi.due)
        // a later reminder that ends "Ignore if paid." does not delete the bill
        assertEquals(1, bills(sig("BESCOM", "Your electricity bill of Rs 1,240 is due on 20 Nov 2026."),
            sig("BESCOM", "Reminder: electricity bill of Rs 1,240 is due on 20 Nov 2026. Ignore if paid.", ms(monday, 12))).size)
    }

    @Test fun `open bills are not closed by an unrelated debit or a chat message`() {
        assertEquals(2, bills(sig("HDFC Bank", "Your credit card bill of Rs 12,450 is due on 25 Nov"),
            sig("HDFC Bank", "Loan EMI of Rs 8,300 is due on 20 Nov", ms(monday, 10)),
            sig("HDFC Bank", "Rs 120 debited from your account to SWIGGY via UPI", ms(monday, 11))).size)
        assertEquals(1, bills(sig("Mr Sharma", "Rent of Rs 15,000 is due by 5 Dec", app = wa),
            sig("Mr Sharma", "I paid the plumber today", ms(monday, 11), wa)).size)
    }

    @Test fun `a receipt closes its bill across apps and SMS headers, by biller and amount`() {
        val bill = sig("AD-BESCOM", "Your electricity bill of Rs 1,240.00 is due on 10 Nov", ms(LocalDate.of(2026, 11, 5), 9))
        assertTrue(bills(bill, sig("PhonePe", "Payment of Rs 1,240 to BESCOM successful", ms(LocalDate.of(2026, 11, 9), 9), "com.phonepe.app")).isEmpty())
        assertTrue(bills(bill, sig("VM-BESCOM", "Thank you for your payment of Rs 1240", ms(LocalDate.of(2026, 11, 9), 9))).isEmpty())
        // a receipt for another amount or another biller closes nothing
        assertEquals(1, bills(bill, sig("PhonePe", "Payment of Rs 999 to BESCOM successful", ms(LocalDate.of(2026, 11, 9), 9), "com.phonepe.app")).size)
        assertEquals(1, bills(bill, sig("PhonePe", "Payment of Rs 1,240 to Airtel successful", ms(LocalDate.of(2026, 11, 9), 9), "com.phonepe.app")).size)
        // same bill written two ways is one bill
        assertEquals(1, bills(bill, sig("VM-BESCOM", "Electricity bill of Rs 1240 is due on 10 Nov", ms(LocalDate.of(2026, 11, 6), 9))).size)
    }

    @Test fun `advertising, order totals, one-time-code texts and zero dues are never bills`() {
        for (text in listOf(
            "JioNet" to "Recharge with Rs 299 and get 2GB/day. Offer valid till 30 Nov",
            "JioNet" to "Recharge with Rs 299 and get 2GB/day. Offer valid till 10 Nov",
            "Amazon" to "iPhone 17 at No Cost EMI starting Rs 4,999/month",
            "AxisBk" to "Pre-approved credit card! Zero joining fees, limit up to Rs 5,00,000. Apply before 30 Nov",
            "HDFC Bank" to "Use code ****** to authorise bill payment of Rs 2,300. Valid till 16 Nov",
            "Airtel" to "Total amount due Rs 0.00",
            "Swiggy" to "Order delivered. Bill total Rs 450",
            "MakeMyTrip" to "Las Vegas package: total fees Rs 90,000 only",
            "HDFC Bank" to "Rs 120 debited from your account to SWIGGY via UPI",
        )) assertTrue(text.second, bills(sig(text.first, text.second, ms(LocalDate.of(2026, 11, 8), 9))).isEmpty())
        val brief = DayBrief.compose(DayBrief.Kind.BILLS, DayBrief.Inputs(now, zone, emptyList(), emptyList(),
            listOf(sig("JioNet", "Recharge with Rs 299 and get 2GB/day. Offer valid till 10 Nov", ms(LocalDate.of(2026, 11, 8), 9))), emptyList()))
        assertFalse(brief.text.contains("overdue")); assertFalse(brief.spoken.contains("needs attention"))
    }

    @Test fun `the amount is the total due and the kind is a whole word`() {
        assertEquals("₹12,450.00", bills(sig("HDFC Bank", "Credit card: Min due Rs 500.00, Total due Rs 12,450.00. Pay by 18-11-2026")).single().amount)
        assertEquals("Insurance premium (LICIndia)", bills(sig("LICIndia", "Your premium of Rs 12,000 is due on 20 Nov")).single().name)
        assertEquals("Broadband bill (Airtel)", bills(sig("Airtel", "Reminder: your broadband bill of Rs 999 is due on 20 Nov")).single().name)
        assertEquals("Tata Power", bills(sig("Tata Power", "Your current bill amount Rs 2,100 is due on 20 Nov")).single().name)
    }

    @Test fun `dates - year rollover, Hindi, due-date binding, and things that are not dates`() {
        val jan3 = LocalDate.of(2027, 1, 3)
        assertEquals(LocalDate.of(2026, 12, 28), LifeDates.dueDate("Your bill was due on 28 Dec", jan3)?.date)
        assertEquals(LocalDate.of(2027, 1, 5), LifeDates.dueDate("due on 5 Jan", monday)?.date)
        assertEquals(monday.plusDays(1), LifeDates.dueDate("बिजली बिल ₹1,240 कल तक भर दें", monday)?.date)
        assertEquals(LocalDate.of(2026, 11, 18), LifeDates.dueDate("बिल 18 नवंबर तक भरें", monday)?.date)
        assertEquals(LocalDate.of(2026, 11, 25), LifeDates.dueDate("Bill generated by BESCOM on 10 Nov 2026 for Rs 1,240. Due date 25/11", monday)?.date)
        assertEquals(LocalDate.of(2026, 11, 12), LifeDates.dueDate("due on 12/11", monday)?.date)
        assertEquals(LocalDate.of(2026, 11, 20), LifeDates.dueDate("due 2026-11-20", monday)?.date)
        assertEquals(LocalDate.of(2026, 11, 27), LifeDates.findAll("next Friday", monday).single().date)
        for (s in listOf("Rs 1.12.50", "v 1.2.26", "I may 5 times", "the sun room key", "Rahul sat next to Priya", "Rahul called kal", "seat 12/11"))
            assertTrue(s, LifeDates.findAll(s, monday).isEmpty())
        // a stale overdue bill is dropped as unknowable, not shown as overdue for months
        assertTrue(bills(sig("BESCOM", "Your electricity bill of Rs 1,240 is due on 2 Oct 2026", ms(LocalDate.of(2026, 9, 25), 9))).isEmpty())
    }

    private fun day(events: List<DayBrief.Event>?, reminders: List<DayBrief.Reminder> = emptyList(), at: Long = now,
                    remembered: List<DayBrief.Remembered> = emptyList(), signals: List<LifeFacts.Signal>? = emptyList(),
                    failed: Boolean = false, remindersOk: Boolean = true, notesOk: Boolean = true) =
        DayBrief.compose(DayBrief.Kind.DAY, DayBrief.Inputs(at, zone, events, reminders, signals, emptyList(), null, remembered, failed, remindersOk, notesOk))

    @Test fun `events - finished ones are gone, all-day follows the DATE, overnight says so, counts are true`() {
        val six = ms(monday, 18)
        val past = listOf(DayBrief.Event("Standup", ms(monday, 7), ms(monday, 7, 30), false), DayBrief.Event("Review", ms(monday, 9), ms(monday, 10), false))
        val b = day(past, at = six)
        assertFalse(b.text.contains("Standup")); assertEquals("Here's your day. Nothing more is on your calendar or reminders today. The full brief is on screen.", b.spoken)
        fun utc(d: LocalDate) = d.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val yesterdayAllDay = DayBrief.Event("Diwali", utc(monday.minusDays(1)), utc(monday), true)
        val todayAllDay = DayBrief.Event("Leave", utc(monday), utc(monday.plusDays(1)), true)
        val morning = day(listOf(yesterdayAllDay, todayAllDay), at = ms(monday, 8))
        assertFalse("yesterday's all-day event must not leak into today in IST", morning.text.contains("Diwali")); assertTrue(morning.text.contains("• All day  Leave"))
        val party = day(listOf(DayBrief.Event("Party", ms(monday.minusDays(1), 22), ms(monday, 2), false)), at = ms(monday, 1))
        assertTrue(party.text, party.text.contains("• Until 2:00 AM  Party  (calendar, started yesterday)"))
        val many = (1..7).map { DayBrief.Event("E$it", ms(monday, 15 + it % 5, it), ms(monday, 21), false) }
        val rem = (1..6).map { DayBrief.Reminder("R$it", ms(monday, 16, it)) }
        assertTrue(day(many, rem).text.contains("…and 3 more"))
        val r = day(emptyList(), remembered = listOf(DayBrief.Remembered("a", monday, now), DayBrief.Remembered("b", monday.plusDays(1), now), DayBrief.Remembered("c", monday.plusDays(1), now)))
        assertTrue(r.spoken, r.spoken.contains("You asked me to remember 1 thing for today and 2 for tomorrow."))
    }

    @Test fun `voice and text both say what could not be read`() {
        val b = day(null, listOf(DayBrief.Reminder("call the plumber", ms(monday, 17)), DayBrief.Reminder("pay rent", ms(monday, 18))))
        assertTrue(b.spoken, b.spoken.contains("You have 2 things on today. I can't see your calendar."))
        val failed = day(emptyList(), signals = null, failed = true, remindersOk = false, notesOk = false)
        assertTrue(failed.text.contains("could not read its captured notifications just now")); assertFalse(failed.text.contains("no notification access"))
        assertTrue(failed.text.contains("Reminders: could not be read just now")); assertFalse(failed.text.contains("Nothing more on your calendar"))
        assertTrue(failed.text.contains("Unknown: your notes could not be read just now"))
        assertTrue(failed.spoken, failed.spoken.contains("I can't see your reminders.") && failed.spoken.contains("I couldn't read your notifications just now"))
    }

    @Test fun `who is waiting - an ask followed by context counts, groups and broadcasts do not`() {
        fun asks(vararg s: LifeFacts.Signal) = LifeFacts.asks(s.toList(), now).map { it.from to it.text }
        assertEquals(listOf("Rahul" to "Can you send the report?"), asks(sig("Rahul", "Can you send the report?", ms(monday, 9), wa), sig("Rahul", "It is for the 5pm meeting", ms(monday, 9, 1), wa)))
        assertTrue(asks(sig("Rahul", "Can you send the report?", ms(monday, 9), wa), sig("Rahul", "never mind", ms(monday, 9, 5), wa)).isEmpty())
        assertTrue(asks(sig("School Parents 5B: Meena", "Anyone has the homework sheet?", ms(monday, 9), wa)).isEmpty())
        assertTrue(asks(sig("BigBazaar", "Sale ends today! Reply STOP to unsubscribe", ms(monday, 9), wa)).isEmpty())
    }

    @Test fun `the lock screen shows a count only`() {
        val b = day(emptyList(), listOf(DayBrief.Reminder("pay Rahul 5000", ms(monday, 17))))
        assertEquals("1 item in your brief. Unlock to read.", MorningBrief.lockedText(b))
        assertNull(MyDayIntent.match("bills"))
        assertEquals("a|1|${"t".hashCode()}|${"x".hashCode()}", com.unoone.agent.notifications.BackfillKey.of("a", 1, "t", "x"))
    }

    // ---------------- review 5 ----------------

    @Test fun `review 5 - advertisements and chat are not bills`() {
        for ((title, text) in listOf(
            "AD-FLPKRT" to "Outstanding deals on smartphones from Rs 9,999. Shop now on Flipkart",
            "VM-CREDAP" to "Don't let your bills stay pending! Pay with CRED and earn up to Rs 1000 in rewards",
            "NoBroker" to "Rent due? Pay rent via credit card on NoBroker and earn rewards worth Rs 2,000",
            "NoBroker" to "Rent agreement at Rs 499 only. Last date 30 Nov. Book now",
            "AD-LOANS" to "Loan of Rs 5,00,000 at 10.5%. EMI from Rs 9,999. Documents pending? Upload now",
            "PhonePe" to "Pay your electricity bill on PhonePe before the due date and earn rewards up to Rs 500",
            "AD-BYJUS" to "Admissions open! Fees Rs 45,000 only. Few seats pending. Enrol today",
            "AD-ACKO" to "Your car insurance premium could be as low as Rs 2,094. Renewal pending? Renew now",
            "AD-ZOMATO" to "Your order is pending payment. Bill total Rs 640",
            "HDFC Bank" to "Maintain balance. Avl Bal Rs 2,300. Home Loan EMI due on 05/12/2026",
        )) assertTrue(text, bills(sig(title, text)).isEmpty())
        assertTrue(bills(sig("Rohit", "bro dinner bill was Rs 2,400, your share 800 pending", app = wa)).isEmpty())
        assertTrue(bills(sig("Mom", "beta maid ki fees pending hai, Rs 500 de dena", app = wa)).isEmpty())
    }

    @Test fun `review 5 - real bills with ordinary boilerplate are kept`() {
        for ((title, text) in listOf(
            "AD-BESCOM" to "Your electricity bill of Rs 1,450 is due on 20-Nov-2026. For queries call toll free 1912",
            "MSEDCL" to "Bill for Consumer code 170012345: electricity bill of Rs 2,310 is due on 22/11/2026.",
            "DPS" to "School fee of Rs 18,000 is due on 25 Nov 2026. Use QR code on portal to pay",
            "Airtel" to "Your Airtel postpaid bill of Rs 799 is due on 21 Nov. Pay now and get Rs 50 cashback",
            "AD-ACTFIB" to "Your ACT Fibernet bill of Rs 1,180 is due on 20 Nov 23:59",
            "LICIndia" to "Your premium of Rs 12,000 is due on 28/11/2026. Ignore if paid",
        )) { val b = bills(sig(title, text)); assertEquals(text, 1, b.size); assertTrue(text, b.single().due != null) }
        val rent = bills(sig("Mr Sharma", "Rent of Rs 25,000 per month is due on 5 Dec", app = wa)).single()
        assertEquals("₹25,000", rent.amount); assertEquals(LocalDate.of(2026, 12, 5), rent.due)
        assertEquals("₹1,450", bills(sig("BESCOM", "Your bill of Rs 1,450, due on 20 Nov")).single().amount)
        assertEquals("Water bill (AD-BWSSB)", bills(sig("AD-BWSSB", "Water bill of Rs 420 is due on 20 Nov. Pay via internet banking")).single().name)
        assertEquals("AD-ACTFIB", bills(sig("AD-ACTFIB", "Your bill of Rs 1,180 (incl. tax) is due on 20 Nov")).single().name)
    }

    @Test fun `review 5 - the amount is the one the words tie to the bill`() {
        fun amt(text: String) = bills(sig("HDFC Bank", text)).single().amount
        assertEquals("₹12,000", amt("HDFC Bank Credit Card bill: Min due Rs 500, Total due Rs 12,000, due date 25/11/2026"))
        assertEquals("₹15,000", amt("Credit card: minimum payment of Rs 750 or total outstanding Rs 15,000 due by 26-Nov-2026"))
        val e = bills(sig("BESCOM", "Your electricity bill is ready. Late fee Rs 100 after due date 20/11/2026. Total Rs 1,450")).single()
        assertEquals("₹1,450", e.amount); assertEquals(LocalDate.of(2026, 11, 20), e.due)
    }

    @Test fun `review 5 - reminders are not receipts and a receipt closes only its own bill`() {
        val bill = sig("BESCOM", "Your electricity bill of Rs 1,450 is due on 14-Nov-2026", ms(LocalDate.of(2026, 11, 8), 9))
        for (later in listOf("REMINDER: electricity bill of Rs 1,450 is overdue. Please ignore if the bill has been paid",
            "Reminder: bill of Rs 1,450 is overdue. Kindly ignore if payment received",
            "We have received your meter reading. Your bill of Rs 1,450 is due on 20 Nov"))
            assertEquals(later, 1, bills(bill, sig("BESCOM", later, ms(monday, 8))).size)
        val card = sig("AD-HDFCBK", "Your credit card bill of Rs 12,000 is due on 25 Nov"); val emi = sig("AD-HDFCBK", "Home loan EMI of Rs 31,000 is due on 20 Nov", ms(monday, 10))
        assertEquals("Loan EMI (AD-HDFCBK)", bills(card, emi, sig("AD-HDFCBK", "Thank you for your payment towards your credit card", ms(monday, 11))).single().name)
        assertEquals(1, bills(sig("ACT", "Your broadband bill of Rs 999 is due on 20 Nov"), sig("AD-NETFLX", "Payment of Rs 999 received for Netflix. Transaction ID 8812", ms(monday, 11))).size)
        val rest = bills(sig("AD-HDFCBK", "Thank you for payment of Rs 2,000. Your outstanding is Rs 10,000 due on 25 Nov 2026")).single()
        assertEquals("₹10,000", rest.amount)
        // the ways a payment is actually reported
        val b2 = sig("BESCOM", "Your electricity bill of Rs 1,450 is due on 18 Nov")
        for ((who, text) in listOf("Google Pay" to "You paid ₹1,450 to BESCOM", "HDFC Bank" to "Rs 1450.00 debited from A/c XX1234 to BESCOM via UPI", "BESCOM" to "Thanks for paying your BESCOM bill"))
            assertTrue(text, bills(b2, sig(who, text, ms(monday, 12))).isEmpty())
        assertTrue(bills(sig("HDFC Bank", "Your EMI of Rs 4,500 will be debited on 05/12/2026"),
            sig("HDFC Bank", "Rs 4,500.00 debited from A/c XX1234 on 05-12-26 towards Loan EMI", ms(LocalDate.of(2026, 12, 5), 9))).isEmpty())
    }

    @Test fun `review 5 - due dates`() {
        fun due(s: String) = LifeDates.dueDate(s, monday)?.date
        assertEquals(LocalDate.of(2026, 11, 18), due("due on 18 Nov 10:30 am")); assertEquals(LocalDate.of(2026, 11, 20), due("Pay by 20 Nov 23:59"))
        assertEquals(LocalDate.of(2026, 11, 25), due("due on 25 Nov 12 noon"))
        for (s in listOf("is due on 25/11/2026. Pay online", "due on 25-11-2026.", "Due date: 2026-11-25.", "last date 25.11.2026.", "Due date 25/11."))
            assertEquals(s, LocalDate.of(2026, 11, 25), due(s))
        assertEquals(LocalDate.of(2026, 11, 30), due("Total amount due as on 31-10-2026 is Rs.5,000. Pay by 30-11-2026"))
        assertEquals(LocalDate.of(2026, 11, 25), due("Please ignore if paid before 10 Nov. Due date is 25 Nov"))
        for (s in listOf("Amount due Rs 540 dated 01/11/2026", "bill is due. Generated on 10 Nov 2026", "EMI due 3/12 of Rs 4500", "due 24/7 support"))
            assertNull(s, due(s))
        assertEquals(LocalDate.of(2026, 12, 5), LifeDates.findAll("5 Dec'26", monday).single().date)
        assertEquals(LocalDate.of(2026, 11, 18), LifeDates.findAll("18-Nov-26", monday).single().date)
        val t0 = System.nanoTime(); LifeDates.dueDate("due ".repeat(30_000) + "18 Nov", monday)
        assertTrue("bounded work on a pathological message", (System.nanoTime() - t0) / 1_000_000 < 2_000)
    }

    @Test fun `review 5 - multi-day events and unreadable notes`() {
        val long = day(listOf(DayBrief.Event("Conference", ms(monday.minusDays(2), 9), ms(monday.plusDays(2), 18), false)))
        assertTrue(long.text, long.text.contains("• All of today, until 18 Nov 6:00 PM  Conference  (calendar, started 14 Nov)"))
        val late = day(listOf(DayBrief.Event("Night shift", ms(monday, 22), ms(monday.plusDays(3), 6), false)))
        assertTrue(late.text, late.text.contains("• 10:00 PM – 19 Nov 6:00 AM  Night shift"))
        val p = DayBrief.compose(DayBrief.Kind.PROMISES, DayBrief.Inputs(now, zone, emptyList(), emptyList(), emptyList(), emptyList(), notesReadable = false))
        assertEquals("I couldn't read your notes just now, so promises are unknown.", p.spoken)
        val d = day(emptyList(), notesOk = false)
        assertTrue(d.spoken, d.spoken.contains("I couldn't read your notes just now"))
        assertTrue(day(emptyList(), signals = null).text.contains("May need a reply\n• Unknown"))
    }

    @Test fun `review 5 - who is waiting leaves out links, reactions, groups and closed asks`() {
        fun asks(vararg s: LifeFacts.Signal) = LifeFacts.asks(s.toList(), now).map { it.from }
        for ((title, text) in listOf("Rahul" to "https://youtu.be/abc?si=abc123", "Neha" to "Reacted 👍 to: \"Can you send the file?\"",
            "Swiggy" to "Your order is on the way. Track: https://sw.gy/t?id=1", "HDFC Bank" to "Dear customer, please rate your recent branch visit",
            "Boss" to "Please find attached the minutes", "Karan" to "Yes I can confirm, see you at 5", "Family" to "Papa: kab aa rahe ho?", "You" to "are you there?"))
            assertTrue(text, asks(sig(title, text, ms(monday, 9), wa)).isEmpty())
        assertTrue(asks(sig("Sana", "Can you call me?", ms(monday, 9), wa), sig("Sana", "ok thanks 👍", ms(monday, 9, 5), wa)).isEmpty())
        assertTrue(asks(sig("Amit", "Can you send me the report?", ms(monday, 9), wa), sig("Amit", "never mind, found it", ms(monday, 9, 5), wa)).isEmpty())
        assertEquals(listOf("Priya"), asks(sig("Priya (2 messages)", "are you coming tonight?", ms(monday, 9), wa)))
    }

    @Test fun `review 5 - which sentences ask for the brief`() {
        for (s in listOf("whats my day", "what’s on today", "what's my day like", "how does my day look today", "Please, my day."))
            assertEquals(s, DayBrief.Kind.DAY, MyDayIntent.match(s))
        assertEquals(DayBrief.Kind.BILLS, MyDayIntent.match("do I have any bills to pay")); assertEquals(DayBrief.Kind.WAITING, MyDayIntent.match("is anyone waiting on me"))
        for (s in listOf("what's up today", "what's happening today", "aaj kya hai?", "what does my day")) assertNull(s, MyDayIntent.match(s))
    }

    // ---------------- review 6 ----------------

    @Test fun `review 6 - a notice that payment FAILED or is missing does not close the bill`() {
        val bill = sig("HDFC Bank", "Your EMI of Rs 15,230 is due on 05-12-2026", ms(monday, 8))
        for (later in listOf("Payment of Rs 15,230 is not received yet. Pay now", "Your payment of Rs 15,230 was not successful. Amount if debited will be refunded",
            "Your payment of Rs 15,230 could not be completed. If amount is debited, it will be reversed",
            "EMI of Rs 15,230 could not be debited due to insufficient balance. Pay now", "We have not received payment of EMI Rs 15,230.",
            "Reminder: EMI of Rs 15,230 due on 05-12-2026 shall be debited from your a/c"))
            assertEquals(later, 1, bills(bill, sig("HDFC Bank", later, ms(monday, 12))).size)
        assertEquals(LocalDate.of(2026, 12, 5), bills(sig("HDFC Bank", "Your EMI of Rs 15,230 is due on 05-12-2026. Last month EMI was debited on 05-11-2026")).single().due)
    }

    @Test fun `review 6 - paid, waived, not due, owed to you, and more adverts are not bills`() {
        for ((title, text) in listOf(
            "Airtel" to "Your Airtel bill of Rs 599 was due on 10 Nov 2026 and is fully paid", "BESCOM" to "Bill of Rs 2,340 is not due yet. No payment pending.",
            "Airtel" to "Your bill of Rs 599 has been waived. Nothing due.", "Uber" to "Trip bill Rs 245 paid by cash. Amount due Rs 0",
            "LICIndia" to "Maturity amount due: Rs 5,00,000 payable to you on 30 Nov", "Landlord Co" to "security deposit refund payment due: Rs 1,500 will be paid by 30 Nov",
            "Zoho" to "Invoice INV-221 of Rs 45,000 raised to Acme Ltd is overdue", "CRED" to "Pay your credit card bill of Rs 10,000 or more on CRED before the due date and get assured gifts",
            "PhonePe" to "Electricity bill due. Pay bill of Rs 500 or more & get Rs 50 back", "PhonePe" to "Bill payment due reminders are now on PhonePe. Pay rent of Rs 20,000 with credit card",
            "Amazon" to "EMI of Rs 2,499 available on your purchase. Total amount payable Rs 29,988", "AD-ACKO" to "Renew your car insurance premium starting Rs 2,094. Policy due for renewal",
            "Gym" to "Membership fees Rs 12,000 per year. Limited seats, last date 30 Nov", "HDFC Bank" to "Rs 1,200 spent on your card at AMAZON. Total outstanding is Rs 23,456",
        )) assertTrue(text, bills(sig(title, text)).isEmpty())
        // chat about someone else's bill, a group, a friend's dinner
        assertTrue(bills(sig("Ravi", "My EMI of Rs 15,000 is due on 5 Dec, can't lend you now", app = wa)).isEmpty())
        assertTrue(bills(sig("Rahul", "the dinner bill was Rs 2400, your share is due :) pay by tomorrow", app = wa)).isEmpty())
        assertTrue(bills(sig("Office group: Ankit", "client invoice of Rs 2,00,000 is due on 20 Nov", app = wa)).isEmpty())
    }

    @Test fun `review 6 - amounts, senders and receipts`() {
        fun amt(text: String) = bills(sig("HDFC Bank", text)).single().amount
        assertEquals("₹15,230", amt("Your loan outstanding is Rs 4,35,000. EMI of Rs 15,230 due on 05-12-2026"))
        assertEquals("₹15,230", amt("EMI due on 05-12-2026. Loan amount Rs 5,00,000. EMI amount Rs 15,230"))
        assertEquals("₹2,340", amt("Your bill for Rs 2,340 is due on 20 Nov. Late payment fee Rs 50 after due date. Total payable after due date Rs 2,390"))
        assertEquals("₹2,340", amt("Previous bill Rs 1,900 paid. Current bill Rs 2,340 due on 20 Nov".replace("paid. ", "cleared. ")))
        assertEquals("₹23,456", amt("Credit card bill due 05-12-2026. Rs 23,456 total, Rs 1,172 minimum."))
        assertEquals("₹12,345", amt("Card bill: Pay Rs 617 (min) or Rs 12,345 (total) by 25 Nov, amount due"))
        assertEquals("₹599", bills(sig("Airtel", "Rs 599 is due on your Airtel postpaid number. Pay by 21 Nov")).single().amount)
        // SMS headers with a suffix are the same biller
        val bill = sig("VM-BESCOM-S", "Your electricity bill of Rs 1,450 is due on 25 Nov")
        assertTrue(bills(bill, sig("AD-BESCOM-T", "Payment of Rs 1,450 received. Thank you", ms(monday, 12))).isEmpty())
        assertEquals(1, bills(bill, sig("AD-BESCOM-G", "Your electricity bill of Rs 1,450 is due on 25 Nov", ms(monday, 12))).size)
        // a friend's chat, another kind of payment, or a recharge closes nothing
        val airtel = sig("Airtel", "Your Airtel postpaid bill of Rs 599 is due on 21 Nov")
        assertEquals(1, bills(airtel, sig("Rahul", "bro airtel is so slow, I paid to get fiber instead", ms(monday, 12), wa)).size)
        assertEquals(1, bills(airtel, sig("Airtel", "Recharge of Rs 599 successful for 98xxxx", ms(monday, 12))).size)
        assertEquals(1, bills(sig("HDFC Bank", "Your credit card bill of Rs 12,000 is due on 25 Nov"),
            sig("HDFC Bank", "Thank you for payment of your insurance premium via HDFC NetBanking", ms(monday, 12))).size)
    }

    @Test fun `review 6 - dates and speech`() {
        fun due(s: String) = LifeDates.dueDate(s, monday)?.date
        assertNull(due("due by 3-4 days")); assertEquals(LocalDate.of(2026, 11, 18), due("due on 18 Nov 1030 hrs"))
        assertEquals(LocalDate.of(2026, 11, 20), due("Bill was due on 10-11-2026. New last date 20-11-2026"))
        assertNull(due("due on Dec 1st week")); assertEquals(LocalDate.of(2026, 11, 26), due("due on Nov 26."))
        assertEquals(LocalDate.of(2026, 11, 25), due("DueDate:25/11/2026")); assertEquals(LocalDate.of(2026, 11, 25), due("due date-25/11/2026"))
        val b = DayBrief.compose(DayBrief.Kind.DAY, DayBrief.Inputs(now, zone, emptyList(), emptyList(), emptyList(), emptyList(), rememberedReadable = false))
        assertTrue(b.text.contains("what you asked me to remember could not be read")); assertTrue(b.spoken, b.spoken.contains("I couldn't read what you asked me to remember just now."))
        val t0 = System.nanoTime(); LifeFacts.asks(listOf(sig("Rahul", "a.".repeat(50_000), ms(monday, 9), wa)), now)
        assertTrue("bounded work on a huge message", (System.nanoTime() - t0) / 1_000_000 < 2_000)
    }

    // ---------------- follow-ups like a person ----------------

    @Test fun `someone said they would, and nothing has come since - one line, their words`() {
        val sat = ms(monday.minusDays(2), 16, 10)
        fun owed(vararg x: LifeFacts.Signal) = LifeFacts.promisedToYou(x.toList(), now).map { it.from to it.text }
        assertEquals(listOf("Rahul" to "I'll send the report tomorrow"), owed(sig("Rahul", "I'll send the report tomorrow", sat, wa)))
        assertEquals(listOf("Amit" to "kal paise bhej dunga"), owed(sig("Amit", "kal paise bhej dunga", sat, wa)))
        // anything after it may be the thing itself; a fresh promise is not yet due; a question, condition or refusal is not a promise
        assertTrue(owed(sig("Rahul", "I'll send the report tomorrow", sat, wa), sig("Rahul", "here it is", ms(monday.minusDays(1), 9), wa)).isEmpty())
        assertTrue(owed(sig("Rahul", "I'll send the report tomorrow", ms(monday, 12), wa)).isEmpty())
        for (t in listOf("will you send the report?", "I'll send it if I find it", "I won't call today", "I will not pay", "maybe I'll call"))
            assertTrue(t, owed(sig("Rahul", t, sat, wa)).isEmpty())
        assertTrue(owed(sig("Office group: Ankit", "I'll share the deck", sat, wa)).isEmpty())
        assertTrue(owed(sig("Rahul", "I'll send the report tomorrow", sat, "com.google.android.gm")).isEmpty())
        val b = day(emptyList(), signals = listOf(sig("Rahul", "I'll send the report tomorrow", sat, wa)))
        assertTrue(b.text, b.text.contains("You may want to follow up\n• Rahul said: \"I'll send the report tomorrow\"  (WhatsApp, Sat 4:10 PM) — nothing from Rahul since."))
        assertTrue(b.text.contains("they may have done it another way")); assertTrue(b.spoken.contains("You may want to follow up with Rahul."))
        assertEquals(1, b.lines)
    }
}
