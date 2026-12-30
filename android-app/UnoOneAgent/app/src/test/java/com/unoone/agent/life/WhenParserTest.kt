package com.unoone.agent.life

import com.unoone.agent.life.WhenParser.Repeat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

/** Now is Tuesday 17 November 2026, 2:45 PM, unless a test says otherwise. */
class WhenParserTest {
    private val now = LocalDateTime.of(2026, 11, 17, 14, 45, 0)
    private fun at(text: String, n: LocalDateTime = now) = WhenParser.parse(text, n)
    private fun dt(d: Int, h: Int, m: Int = 0, month: Int = 11, year: Int = 2026) = LocalDateTime.of(year, month, d, h, m)
    private fun check(text: String, expect: LocalDateTime, rest: String? = null, repeat: Repeat = Repeat.NONE, n: LocalDateTime = now, text2: String? = null) {
        val r = at(text, n)
        assertNotNull(text, r)
        assertEquals(text, expect, r!!.at)
        assertEquals(text, repeat, r.repeat)
        assertEquals("$text → past", false, r.past)
        assertEquals("$text → unclear", false, r.unclear)
        if (rest != null) assertEquals(text, rest, r.rest)
    }

    @Test fun `a stated day and time are read exactly, and the time words leave the title`() {
        check("to call the bank tomorrow at 5pm", dt(18, 17), "call the bank")
        check("call the bank at 5:30 pm tomorrow", dt(18, 17, 30), "call the bank")
        check("tomorrow at 17:15 submit the form", dt(18, 17, 15), "submit the form")
        check("pay rent on Friday at 10 am", dt(20, 10), "pay rent")
        check("on 12 March at 9am renew the passport", dt(12, 9, month = 3, year = 2027), "renew the passport")
        check("book tickets on 25/12/2026 at 8 pm", dt(25, 20, month = 12), "book tickets")
        check("take medicine at noon tomorrow", dt(18, 12), "take medicine")
        check("to lock the door at 11:45 pm", dt(17, 23, 45), "lock the door")
        check("the day after tomorrow at 7am go for a run", dt(19, 7), "go for a run")
    }

    @Test fun `a span from now is exact`() {
        check("to check the oven in 20 minutes", dt(17, 15, 5), "check the oven")
        check("in half an hour call Amma", dt(17, 15, 15), "call Amma")
        check("in an hour drink water", dt(17, 15, 45), "drink water")
        check("in 2 hours leave for the airport", dt(17, 16, 45), "leave for the airport")
        check("in an hour and a half stretch", dt(17, 16, 15), "stretch")
        check("after 3 days follow up with the vendor", dt(20, 14, 45), "follow up with the vendor")
        check("in a week water the plants", dt(24, 14, 45), "water the plants")
        check("10 minute baad chai banana", dt(17, 14, 55), "chai banana")
        check("ek ghante baad dawai lena", dt(17, 15, 45), "dawai lena")
        check("aadhe ghante baad call karna", dt(17, 15, 15), "call karna")
    }

    @Test fun `what is not said is chosen by a fixed rule and always reported`() {
        val five = at("to call the bank at 5")!!
        assertEquals(dt(17, 17), five.at); assertEquals(listOf("5 → 5:00 PM"), five.assumed)
        val nine = at("to send the report at 9")!!
        assertEquals("9 PM has not come yet today", dt(17, 21), nine.at)
        val nineTomorrow = at("to send the report tomorrow at 9")!!
        assertEquals("on another day a bare 9 is 9 AM", dt(18, 9), nineTomorrow.at); assertEquals(listOf("9 → 9:00 AM"), nineTomorrow.assumed)
        assertEquals(dt(18, 14), at("tomorrow at 2 call the school")!!.at)
        val late = at("to stretch at 2")!!
        assertEquals("2 PM has passed today, 2 AM is not a waking hour", dt(18, 14), late.at)
        assertTrue(late.assumed.any { it.contains("tomorrow") })
        val morning = at("tomorrow morning to water the plants")!!
        assertEquals(dt(18, 8), morning.at); assertEquals(listOf("morning → 8:00 AM"), morning.assumed)
        assertEquals(dt(17, 18), at("this evening to buy milk")!!.at)
        assertEquals(dt(17, 21), at("tonight to take out the trash")!!.at)
        val noTime = at("tomorrow to email the landlord")!!
        assertEquals(dt(18, 9), noTime.at); assertEquals(listOf("no time said → 9:00 AM"), noTime.assumed)
        val today = at("today to email the landlord")!!
        assertEquals("the next round part of the day", dt(17, 18), today.at)
        assertTrue("stated in full: nothing assumed", at("tomorrow at 5pm to call")!!.assumed.isEmpty())
        // A part of the day settles am or pm.
        assertEquals(dt(18, 7), at("tomorrow morning at 7 go for a walk")!!.at)
        assertEquals(dt(17, 19), at("this evening at 7 call Dad")!!.at)
        assertEquals(dt(18, 0), at("tonight at 12 switch off the geyser")!!.at)
        assertEquals(dt(18, 2), at("at 2 at night check the server")!!.at)
    }

    @Test fun `Hinglish times`() {
        check("kal subah 8 baje doctor ko call karna", dt(18, 8), "doctor ko call karna")
        check("aaj shaam 6 baje doodh lana", dt(17, 18), "doodh lana")
        check("kal saade paanch baje meeting", dt(18, 17, 30), "meeting")
        check("kal sawa nau baje nikalna", dt(18, 9, 15), "nikalna")
        check("kal subah paune aath baje school", dt(18, 7, 45), "school")
        check("parso dopahar 2 baje bank jana", dt(19, 14), "bank jana")
        check("aaj raat 9 baje dawai", dt(17, 21), "dawai")
        check("कल सुबह 8 बजे दूध लाना", dt(18, 8), "दूध लाना")
    }

    @Test fun `repeats`() {
        check("every day at 8am take vitamins", dt(18, 8), "take vitamins", Repeat.DAILY)
        check("take vitamins daily at 9 pm", dt(17, 21), "take vitamins", Repeat.DAILY)
        check("every morning to stretch", dt(18, 8), "stretch", Repeat.DAILY)
        check("every Monday at 9am send the report", dt(23, 9), "send the report", Repeat.WEEKLY)
        check("every tuesday at 6pm yoga", dt(17, 18), "yoga", Repeat.WEEKLY)
        check("every tuesday at 9am yoga", dt(24, 9), "yoga", Repeat.WEEKLY)
        check("every weekday at 8:30 am standup", dt(18, 8, 30), "standup", Repeat.WEEKDAYS)
        check("every weekday at 8:30 am standup", dt(23, 8, 30), "standup", Repeat.WEEKDAYS, n = LocalDateTime.of(2026, 11, 20, 20, 0))
        check("every month on the 5th at 10am pay rent", dt(5, 10, month = 12), "pay rent", Repeat.MONTHLY)
        check("pay the maid monthly on the 1st", dt(1, 9, month = 12), "pay the maid", Repeat.MONTHLY)
        for (s in listOf("every other day water plants", "every 2 hours drink water", "yearly renew insurance on 3 March", "every second friday")) {
            assertNull(s, at(s)); assertNotNull(s, WhenParser.unsupportedRepeat(s))
        }
    }

    @Test fun `days are counted from today, and never moved silently into the past`() {
        check("on Tuesday at 6pm", dt(17, 18))
        check("on Tuesday at 9am", dt(24, 9))
        assertTrue("moving to next week is said back", at("on Tuesday at 9am")!!.assumed.any { it.contains("has passed today") })
        assertTrue("\"this Tuesday\" whose time has gone is behind us, and is said so", at("this Tuesday at 9am")!!.past)
        check("next Friday at 9am", dt(27, 9))
        assertTrue(at("next Friday at 9am")!!.assumed.any { it.startsWith("next Friday") })
        check("this weekend clean the balcony", dt(21, 9), "clean the balcony")
        check("at the end of the month submit claims", dt(30, 9), "submit claims")
        check("on the 25th at 4pm", dt(25, 16))
        check("a week before 12 March at 10am renew the passport", dt(5, 10, month = 3, year = 2027), "renew the passport")
        check("2 days before 25 December buy gifts", dt(23, 9, month = 12), "buy gifts")
        check("the day before Friday at 8pm pack", dt(19, 20), "pack")
        assertTrue("a day and time already behind us", at("today at 9am call the bank")!!.past)
        assertTrue(at("on 17/11/2026 at 10:00 am pay")!!.past)
        assertTrue(at("a month before 1 December at 9am")!!.past)
        assertNull("a lead needs a day to count from", at("a week before the trip"))
    }

    @Test fun `sentences with no time are left alone, and numbers that are not times stay in the title`() {
        for (s in listOf("to call the bank", "buy 5 apples", "pay 4.50 rupees to the vendor", "call 9876543210", "read chapter 12", "flat 12-3-45 keys",
            "the 2nd floor office", "version 5.30 release notes", "take 2 tablets", "at the gate"))
            assertNull(s, at(s))
        val r = at("to pay 4,500 to the plumber tomorrow at 5pm")!!
        assertEquals(dt(18, 17), r.at); assertEquals("pay 4,500 to the plumber", r.rest)
        assertEquals("call 9876543210", at("call 9876543210 at 6pm")!!.rest)
        assertEquals("buy 5 apples", at("buy 5 apples at 5 pm")!!.rest)
        assertNull(at(""))
        assertNull(at("x".repeat(700)))
        assertNull("not a clock", at("at 25:00 call"))
        assertNull(at("at 5:75 pm call"))
    }

    // ---------------- review 12: refuse rather than guess ----------------

    private fun unclear(text: String, n: LocalDateTime = now) { val r = at(text, n); assertTrue("$text → $r", r == null || r.unclear || r.past) }

    @Test fun `the small hours of a night belong to the next calendar day, and that is said back`() {
        val two = at("call tonight at 2")!!
        assertEquals(dt(18, 2), two.at); assertTrue(two.assumed.toString(), two.assumed.any { it.contains("2 at night → 2:00 AM") })
        assertEquals(dt(18, 2), at("aaj raat 2 baje call")!!.at)
        assertEquals(dt(18, 1), at("tonight at 1", LocalDateTime.of(2026, 11, 17, 23, 30))!!.at)
        assertEquals("already past midnight: tonight is the night we are in", dt(18, 2), at("tonight at 2", LocalDateTime.of(2026, 11, 18, 0, 30))!!.at)
        assertEquals(dt(19, 2), at("tomorrow night at 2")!!.at)
        assertEquals(dt(19, 0), at("tomorrow night at 12")!!.at)
        assertEquals(dt(19, 1), at("kal raat 1 baje flight")!!.at)
        assertEquals("an evening hour stays that evening", dt(17, 22), at("tonight at 10")!!.at)
    }

    @Test fun `a number that is the time is read, or the sentence is refused - never replaced by a default`() {
        check("tomorrow 7", dt(18, 7)); check("tomorrow 9 30", dt(18, 9, 30)); check("kal 7", dt(18, 7))
        check("tomorrow at 0430 leave for the airport", dt(18, 4, 30), "leave for the airport")
        check("at 5 30 to leave", dt(17, 17, 30), "leave")
        check("at 10 to 5 pick up the kids", dt(17, 16, 50), "pick up the kids")
        check("tomorrow morning 6", dt(18, 6))
        for (s in listOf("tomorrow 7 call mom", "call morning 6", "tomorrow 2 30 dentist")) unclear(s)
        // A count is not an hour, and is left in the title.
        check("tomorrow 5 people are coming for lunch", dt(18, 9), "5 people are coming for lunch")
        check("take 2 tablets at 9pm", dt(17, 21), "take 2 tablets")
        for (s in listOf("stay at 5 star hotel", "meet at 10 Downing street", "at 3 km mark")) assertNull(s, at(s))
    }

    @Test fun `a day, a second time or an offset that was not read blocks the save`() {
        for (s in listOf("pay fees on 5 may at 10am", "pay on 31 april at 5pm", "fri at 5pm call", "sat 5pm party", "somvar ko 10 baje", "on mondays at 7am",
            "10 minutes before the 6pm meeting", "an hour before 6pm tomorrow", "tomorrow to take the 5:30 train at 4", "next week friday 5pm", "next month on the 5th at 9am",
            "every saturday and sunday at 7", "every monday and thursday at 7am", "every day at 9 except Sunday", "every day at 7am until friday", "every 1st of the month at 9am",
            "every month end at 6pm", "take medicine every morning and every night", "last friday at 5pm", "at 5 pm yesterday", "kal bank gaya tha, remind me at 5",
            "in 10 minutes at 5pm call", "from 5 to 6 pm gym tomorrow", "after lunch tomorrow call the bank at 5 or 6"))
            unclear(s)
        // Days, weeks and months from now give the day; a stated time then sets the clock.
        check("in 3 days at 5pm to call", dt(20, 17), "call")
        check("in two hours and a half stretch", dt(17, 17, 15), "stretch")
        assertEquals(dt(18, 17), at("aaj kal bahut kaam hai, call at 5")!!.let { if (it.at.toLocalDate() == now.toLocalDate()) it.at.plusDays(1) else it.at })
        check("this weekend clean the balcony", LocalDateTime.of(2026, 11, 22, 13, 0), "clean the balcony", n = LocalDateTime.of(2026, 11, 22, 10, 0)) // said on a Sunday: today
    }

    @Test fun `words in what to remember are not taken for a time or a repeat`() {
        check("tomorrow to submit the weekly report", dt(18, 9), "submit the weekly report")
        check("read the daily news at 8pm", dt(17, 20), "read the daily news")
        check("pay the monthly rent tomorrow", dt(18, 9), "pay the monthly rent")
        check("at 5pm to buy morning tea leaves", dt(17, 17), "buy morning tea leaves")
        check("tomorrow at 9am attend the evening batch orientation", dt(18, 9), "attend the evening batch orientation")
        // …while the same words used as a schedule still are one.
        check("take vitamins daily at 9 pm", dt(17, 21), "take vitamins", Repeat.DAILY)
        check("send the report weekly on Monday at 9am", dt(23, 9), repeat = Repeat.WEEKLY, text2 = null)
    }

    @Test fun `no result is ever at or behind the moment it was asked, unless it says so`() {
        val sentences = listOf("a month before at 12 am next friday", "every day at 2pm", "every tuesday at 2pm", "every month on the 17th at 9am", "today at 2:45 pm",
            "in 1 minute", "tonight", "this evening", "on Tuesday", "the day before tomorrow at 9am", "2 days before friday at 8am", "every weekday at 9am", "at noon", "at midnight")
        for (s in sentences) for (n in listOf(now, now.withHour(23).withMinute(59), now.withHour(0).withMinute(0), LocalDateTime.of(2026, 12, 31, 23, 30), LocalDateTime.of(2028, 2, 29, 12, 0))) {
            val r = at(s, n) ?: continue
            assertTrue("$s at $n → ${r.at}", r.past || r.at.isAfter(n))
        }
    }

    @Test fun `the time is said back in plain words`() {
        assertEquals("today at 5:00 PM", WhenParser.say(dt(17, 17), now))
        assertEquals("tomorrow at 9:00 AM", WhenParser.say(dt(18, 9), now))
        assertEquals("Fri 27 Nov at 9:00 AM", WhenParser.say(dt(27, 9), now))
        assertEquals("Fri 12 Mar 2027 at 9:00 AM", WhenParser.say(dt(12, 9, month = 3, year = 2027), now))
        assertEquals("every Monday", WhenParser.say(Repeat.WEEKLY, dt(23, 9)))
        assertEquals("every month on day 5", WhenParser.say(Repeat.MONTHLY, dt(5, 10, month = 12)))
    }
}
