package com.unoone.agent.life

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.unoone.agent.storage.db.UnoOneDatabase
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/** Living memory: remember, update (keeping what was said before), recall by quoting, forget. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LivingMemoryTest {
    private lateinit var db: UnoOneDatabase
    private lateinit var memory: LivingMemoryService
    private val zone = ZoneId.of("Asia/Kolkata")
    private fun at(day: Int, h: Int, m: Int = 0) = ZonedDateTime.of(2026, 11, day, h, m, 0, 0, zone).toInstant().toEpochMilli()
    private val mon = at(16, 14, 45)

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), UnoOneDatabase::class.java).allowMainThreadQueries().build()
        memory = LivingMemoryService(db.memoryDao())
    }
    @After fun tearDown() { db.close() }
    private suspend fun say(s: String, now: Long = mon, implicit: Boolean = true) = memory.handle(s, implicit, now, zone)
    private suspend fun active() = memory.facts().filter { it.status == LivingMemory.Status.ACTIVE }.map { it.text }.toSet()

    @Test fun `remember, then recall in the owner's own words with when it was said`() = runBlocking {
        assertEquals("I'll remember: \"Rahul's flight lands Friday 6pm\".", say("remember that Rahul's flight lands Friday 6pm", at(14, 9)))
        assertEquals("You told me: \"Rahul's flight lands Friday 6pm\" (Sat 9:00 AM).", say("when does Rahul's flight land?"))
        assertEquals("You told me: \"Rahul's flight lands Friday 6pm\" (Sat 9:00 AM).", say("what did I tell you about Rahul's flight"))
        assertEquals("You told me: \"Rahul's flight lands Friday 6pm\" (Sat 9:00 AM).", say("what did I tell you about Friday?"))
        for (s in listOf("remember, my locker is 14", "remember my bike is at the garage", "don’t forget that Priya likes tea", "याद रखो कि दूध खत्म है"))
            assertTrue(s, say(s)!!.startsWith("I'll remember"))
    }

    @Test fun `a new number, time or date for the same thing UPDATES it and shows what it replaced`() = runBlocking {
        say("remember that my locker is 14", at(10, 9))
        val reply = say("remember that my locker is 22")!!
        assertTrue(reply, reply.startsWith("Updated. Now: \"my locker is 22\". Before: \"my locker is 14\"."))
        assertEquals(setOf("my locker is 22"), active())
        assertEquals("You told me: \"my locker is 22\" (today 2:45 PM). Before that you said: \"my locker is 14\".", say("what is my locker number?"))
        say("remember that my flight is at 6 pm"); say("remember that my flight is at 9 pm")
        say("remember that the meeting is on Friday"); say("remember that the meeting is on Monday")
        say("remember that Rahul's flight lands Friday"); say("remember that Rahul's flight lands Saturday")
        say("remember that Mom's birthday is 5 March"); say("remember that my mom's birthday is on 6 March")
        assertEquals(setOf("my locker is 22", "my flight is at 9 pm", "the meeting is on Monday", "Rahul's flight lands Saturday", "my mom's birthday is on 6 March"), active())
        assertTrue(say("actually my locker is 31")!!.startsWith("Updated. Now: \"my locker is 31\""))
        // only the latest earlier version is kept: 100 updates do not fill the memory
        for (n in 1..100) say("remember that my locker is ${100 + n}")
        assertEquals(2, db.memoryDao().getByTypeList(LivingMemory.TYPE).count { it.value.contains("locker") })
    }

    @Test fun `review 5 - same subject with another kind of value keeps BOTH and offers replace it`() = runBlocking {
        val pairs = listOf("Priya is my sister" to "Priya is vegetarian", "my car is parked on level 2" to "my car is a Honda City",
            "I love my wife" to "I love mangoes", "Rahul is my manager" to "Rahul is a nice guy")
        for ((a, b) in pairs) {
            say("remember that $a")
            val r = say("remember that $b")!!
            assertEquals("I'll remember: \"$b\". I also have: \"$a\". I kept both — if the new one replaces it, say \"replace it\".", r)
        }
        assertEquals(8, active().size)
        // the offer is taken up only right after it was made
        say("remember that my landlord is Mr Sharma"); say("remember that my landlord is Mr Verma")
        assertEquals("Replaced. Now: \"my landlord is Mr Verma\". Before: \"my landlord is Mr Sharma\".", say("replace it"))
        assertFalse(active().contains("my landlord is Mr Sharma"))
        assertNull("no offer pending", say("replace it"))
        say("remember that Asha is my aunt"); say("remember that Asha is tall"); say("what do you remember")
        assertNull("another request in between cancels the offer", say("replace it"))
        // an earlier version can be forgotten by what it said
        assertEquals("Forgotten and deleted the earlier version: \"my landlord is Mr Sharma\".", say("forget about Sharma"))
        assertEquals("You told me: \"my landlord is Mr Verma\" (today 2:45 PM).", say("what did I tell you about my landlord"))
    }

    @Test fun `review 4 and 5 - a statement never replaces a DIFFERENT thing`() = runBlocking {
        val keep = listOf("Rahul's wife is Priya", "Rahul's phone number is 9812345678", "my car service is due Friday", "Priya works at Infosys",
            "Vikas's number is 98100", "Priya's meeting with the bank is on Monday", "the team meeting room is B2", "Monday's meeting is at 10",
            "Gate 4 opens at 6", "my flight on Friday is at 6 am", "November rent is paid", "Dad's appointment at Apollo is on Monday",
            "Flight 6E 204 lands at 9", "Room 204 is on the second floor", "Father in law arrives Monday", "I work at Infosys", "the shop closes at 9")
        keep.forEach { say("remember that $it") }
        for (n in 1..20) say("remember that Person$n's flight lands Friday")
        val more = listOf("Rahul's wife's birthday is 3 May", "Rahul's office number is 08012345678", "my car insurance is due in March",
            "Priya's brother works at Wipro", "Vika's number is 98200", "Rahul's flight lands Saturday", "Tuesday's meeting is at 3",
            "Gate 5 opens at 7", "my flight on Monday is at 9 pm", "December rent is due on 5th", "Dad's appointment at Fortis is on Friday",
            "Flight 6E 512 lands at 11", "Room 305 is on the third floor", "Father is diabetic", "I work in the night shift", "the shop is closed on Sunday")
        more.forEach { assertTrue(it, say("remember that $it")!!.startsWith("I'll remember: \"$it\".")) }
        assertEquals(keep.size + 20 + more.size, active().size)
    }

    @Test fun `review 4 and 5 - requests to DO something, chat and general questions are never memory commands`() = runBlocking {
        listOf("Rahul's flight lands Friday", "my car insurance expires in March", "my car is parked on level 3", "Priya works at Infosys",
            "I have to send Rahul the contract", "James is allergic to nuts", "Rahul is my manager", "the meeting is on Friday", "I love mangoes",
            "Rahul's phone number is 98765 43210", "Priya lives in Pune", "my wife's birthday is 3 Jan", "Rahul's manager is Anil",
            "my health insurance is with Star Health", "the prime minister visits India Gate on 26 Jan", "capital gains tax applies on India shares",
            "Priya is allergic to peanuts so no peanuts at dinner", "lunch with Sameer is at Truffles on Friday", "my plans for Diwali are in Jaipur").forEach { say("remember that $it") }
        val before = active()
        for (s in listOf("can you draft an email to Rahul about his flight?", "when is Rahul's flight to Delhi next month, can you check online?",
            "what is insurance?", "how do I renew car insurance online?", "is there parking on level 3 of Phoenix mall?",
            "what do you know about electric cars?", "what do you remember about the Mughal empire?", "do you remember to lock the door?",
            "update Rahul about the flight delay", "no, send Priya the Infosys offer letter", "no, don't send it to Rahul",
            "forget about the party invite, draft a mail to Rahul instead", "forget my grocery note", "forget the alarm",
            "sorry I forgot my password again", "update my password on Netflix", "no I did not get the otp", "is the jam allergic?",
            "remember that time we went to Goa?", "Remember that time we went to Goa", "actually send the report to Priya",
            "actually I think the weather is nice today", "what is the capital of France?", "who is Rahul?",
            "Actually, Rahul is a nice guy", "actually the meeting is boring", "actually my car is fine, thanks", "actually I love that idea",
            "Where is my phone?", "When is my flight?", "Is Rahul's flight on time?", "Where do I live?", "What is my wife's name?", "Who is my manager?",
            "how is my health?", "who is the prime minister of India?", "what is the capital of India?",
            "forget about dinner tonight", "forget about lunch", "forget about the plane",
            "remember that song Tum Hi Ho, play it", "remember that restaurant we went to last week, book a table there for tonight",
            "don't forget that you have to draft the email to Rahul now", "remember Rahul is waiting, call him now", "remember to buy milk"))
            assertNull(s, say(s))
        assertEquals(before, active())
    }

    @Test fun `questions meet their facts across word forms - and only the same word`() = runBlocking {
        listOf("the shop closes at 9", "Rahul lives in Pune", "Asha leaves on Sunday", "my car is parked on level 3", "my wifi name is Tiger5G").forEach { say("remember that $it") }
        assertTrue(say("when does the shop close?")!!.contains("the shop closes at 9"))
        assertTrue(say("where does Rahul live?")!!.contains("Rahul lives in Pune"))
        assertTrue(say("when does Asha leave?")!!.contains("Asha leaves on Sunday"))
        assertTrue(say("where is my car parked?")!!.contains("level 3"))
        assertTrue(say("what's my wifi called?")!!.contains("Tiger5G"))
        assertNull(say("where is my car parked?", implicit = false))
        assertEquals("You haven't told me anything about that. Say \"remember that …\" and I will keep it.", say("what did I tell you about the Mughal empire"))
        for ((a, b) in listOf("boss" to "bose", "rashid" to "rashi", "card" to "care", "cars" to "care", "plans" to "plane", "find" to "fine", "land" to "lane",
            "jam" to "james", "arvind" to "arvin", "hats" to "hate", "wind" to "wine")) assertFalse("$a/$b", LivingMemory.sameWord(a, b))
        for ((a, b) in listOf("close" to "closes", "live" to "lives", "stop" to "stopped", "plan" to "planning", "baby" to "babies", "land" to "landing", "park" to "parked"))
            assertTrue("$a/$b", LivingMemory.sameWord(a, b))
    }

    @Test fun `remember also keeps both and saying it twice stores it once`() = runBlocking {
        say("remember that Priya likes tea"); say("remember also that Priya likes coffee")
        assertEquals(setOf("Priya likes tea", "Priya likes coffee"), active())
        assertEquals("I already have that: \"Priya likes tea\".", say("remember that priya likes tea"))
        assertEquals(2, memory.facts().size)
        // told-recall shows three and says there are more
        for (c in listOf("juice", "milk", "soda")) say("remember also that Priya likes $c")
        assertTrue(say("what did I tell you about Priya")!!.endsWith("…and 2 more. Say \"what do you remember\" to see everything."))
    }

    @Test fun `forget needs the exact sentence or the whole subject, and really deletes it with its history`() = runBlocking {
        say("remember that my locker is 14"); say("remember that my locker is 22"); say("remember that my gym locker is 9")
        say("remember that the team meeting room is B2")
        assertNull("a word is not enough", say("forget that meeting")); assertEquals(3, active().size)
        assertEquals("Forgotten and deleted: \"my locker is 22\".", say("forget that my locker is 22"))
        assertTrue("nothing about that locker is left, not even the earlier version",
            db.memoryDao().getByTypeList(LivingMemory.TYPE).none { it.value.contains("my locker is") })
        assertEquals("Forgotten and deleted: \"my gym locker is 9\".", say("forget about my gym locker"))
        assertEquals("Forgotten and deleted: \"the team meeting room is B2\".", say("forget about the team meeting room"))
        say("remember that Priya likes tea"); say("remember also that Priya likes coffee")
        assertTrue(say("forget about what Priya likes")!!.startsWith("Which one should I forget?"))
        assertEquals("Forgotten and deleted: \"Priya likes tea\".", say("forget that Priya likes tea"))
        assertEquals(setOf("Priya likes coffee"), active())
    }

    @Test fun `review 4 and 5 - secrets are refused, never stored, never shown`() = runBlocking {
        for (s in listOf("my ATM PIN is 4821", "my UPI PIN is 123456", "my netbanking passcode is Tiger@99",
            "my debit card number is 4111 1111 1111 1111 expiry 08/29", "my Aadhaar is 1234 5678 9012", "my PAN is ABCDE1234F",
            "my SBI account number is 30212345678 IFSC SBIN0001234", "my wifi password is hunter2", "the cvv is 123", "my ATM PIN is 4821 until Tuesday",
            "my ATM pin code is 4321", "my id is 123456789012", "my PAN is abcde1234f", "my SBI account is 30123456789", "my gmail pass is hunter2",
            "my netflix login is rahul@gmail.com / Qwerty@123", "my passport number is Z1234567", "the door code is 1234",
            "the locker combination is 4-8-15", "my adhaar number is 123456789012", "my amex is 3782 822463 10005", "my savings account is 3012 3456 789",
            "my pass code is 4321", "my pwd is hunter2", "my laptop passwd is hunter2", "the security code is 123 on the back", "मेरा पासकोड 1234 है",
            "मेरा खाता नंबर 30123456789 है", "my voter id is ABC1234567"))
            assertEquals(s, LivingMemory.SECRET_REFUSAL, say("remember that $s"))
        assertEquals(0, db.memoryDao().getByTypeList(LivingMemory.TYPE).size)
        for (s in listOf("Rahul's phone number is 9812345678", "the pin code of Pune office is 411001", "the A/C service is due on 20 Nov",
            "mom's credit card bill is due on the 5th", "the bank helpline is 1800 1234 5678", "the PAN card office closes at 5",
            "घर का पिन कोड 560038 है", "the meter reading was 1234 5678 9012", "my flight is 6E 204", "my upi id is rahul@okaxis"))
            assertTrue(s, say("remember that $s")!!.startsWith("I'll remember"))
    }

    @Test fun `list everything, newest first`() = runBlocking {
        say("remember that my locker is 14", at(10, 9)); say("remember that Priya likes tea", at(12, 9))
        assertEquals("What you asked me to remember:\n• \"Priya likes tea\" (Thu 9:00 AM)\n• \"my locker is 14\" (Tue 9:00 AM)", say("what do you remember"))
        assertEquals(say("what do you remember"), say("show my memory"))
    }

    @Test fun `review 4 and 5 - remembered dates`() {
        fun dated(s: String, told: Long = mon) = LivingMemory.dated(listOf(LivingMemory.Fact(1, s, told)), zone, LocalDate.of(2026, 11, 16)).map { it.second }
        for (s in listOf("the sun room key is under the mat", "Rahul sat next to Priya at the wedding", "Rahul called kal", "I may 5 times be late",
            "app version is v 1.2.26", "only 2 may attend", "10 mar gaye", "In June 30,000 people came", "Flat 12-3-45 is ours", "version 10.2.2026 is out", "Black Friday sale was good"))
            assertTrue(s, dated(s).isEmpty())
        assertEquals(listOf(LocalDate.of(2026, 11, 22)), dated("Asha leaves on Sunday"))
        val jan = ZonedDateTime.of(2026, 1, 10, 9, 0, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals(listOf(LocalDate.of(2026, 11, 17)), dated("Mom's birthday is 17 Nov", jan))
        assertEquals("a birthday comes round every year", listOf(LocalDate.of(2027, 1, 5)), dated("Dad's birthday is 5 Jan", jan))
        assertEquals(listOf(LocalDate.of(2026, 6, 20)), dated("my passport expires on 20 June", jan))
        assertEquals(listOf(LocalDate.of(2026, 11, 17)), dated("dentist on 17 Nov 10 am"))
        assertTrue("a day that has passed is not a day to show", dated("I met Rahul last Tuesday").isEmpty())
    }

    @Test fun `review 6 - the subject is word for word - pronouns, direction and order matter`() = runBlocking {
        val pairs = listOf("her birthday is on 5 March" to "his birthday is on 12 June", "his salary is 50000" to "her salary is 70000",
            "the flight to Delhi is at 5" to "the flight from Delhi is at 9", "my train from Delhi to Agra is at 6 am" to "my train from Agra to Delhi is at 9 pm",
            "the payment to Ravi is 5000" to "the payment from Ravi is 8000")
        for ((a, b) in pairs) { say("remember that $a"); assertEquals(b, "I'll remember: \"$b\".", say("remember that $b")) }
        say("remember that the meeting is at 6"); assertNull(say("actually, her meeting is at 7"))
        assertEquals(11, active().size)
    }

    @Test fun `review 6 - only a pure number, clock time or day is replaced silently, and only by the same kind`() = runBlocking {
        for ((v, kind) in listOf("14" to LivingMemory.Measure.NUMBER, "85,000" to LivingMemory.Measure.NUMBER, "at 6 pm" to LivingMemory.Measure.TIME,
            "8:40 pm" to LivingMemory.Measure.TIME, "at 8" to LivingMemory.Measure.TIME, "on Friday" to LivingMemory.Measure.DATE, "5 March" to LivingMemory.Measure.DATE,
            "Friday 6pm" to LivingMemory.Measure.DATE, "on 5th" to LivingMemory.Measure.DATE, "tomorrow" to LivingMemory.Measure.DATE))
            assertEquals(v, kind, LivingMemory.measure(v))
        for (v in listOf("5 feet tall", "in 2nd standard", "at 14 MG Road", "on 3rd floor", "in May fair hotel", "6E 204", "2 BHK", "85 lakh", "1200 sqft",
            "2 hours late", "500 rupees per head", "B2", "at Taj", "Mr Sharma"))
            assertNull(v, LivingMemory.measure(v))
        say("remember that my son is 5")
        for (s in listOf("my son is 5 feet tall", "my son is in 2nd standard", "my son is at 14 MG Road")) assertFalse(s, say("remember that $s")!!.startsWith("Updated"))
        say("remember that the party is on Saturday"); assertFalse("a time does not replace a day", say("remember that the party is at 8 pm")!!.startsWith("Updated"))
        say("remember that dinner is at 8"); assertNull(say("actually dinner is 2 hours late")); assertNull(say("actually, dinner is 500 rupees per head"))
        assertTrue(active().containsAll(listOf("my son is 5", "the party is on Saturday", "dinner is at 8")))
    }

    @Test fun `review 6 - replace it answers only the offer just made, for one sentence`() = runBlocking {
        say("remember that Priya is my sister"); say("remember that Priya is vegetarian")
        assertNull(say("play some music")); assertNull("something else was said in between", say("replace it"))
        say("remember that Asha is my aunt"); say("remember that Asha is tall")
        assertNull(say("what time is it", implicit = false)); assertNull(say("replace it"))
        // an "Updated" reply made no offer
        say("remember that my son is in class 5"); say("remember that my son is 5"); assertTrue(say("remember that my son is 6")!!.startsWith("Updated"))
        assertNull(say("replace it")); assertTrue(active().contains("my son is in class 5"))
        // several same-subject sentences: all kept, no offer
        val r = say("remember that Priya is allergic to nuts")!!
        assertTrue(r, r.endsWith("I kept them all.")); assertNull(say("replace it"))
        assertTrue(active().containsAll(listOf("Priya is my sister", "Priya is vegetarian", "Priya is allergic to nuts")))
    }

    @Test fun `review 6 - the value must fit the question, and an and-instruction is not a fact`() = runBlocking {
        listOf("my meeting is at 10 on Monday", "my Monday meeting is at 9", "my son is 5", "my car is in the garage", "my landlord is Mr Sharma",
            "Rahul's number is 9811122233").forEach { say("remember that $it") }
        for (s in listOf("when is my Tuesday meeting", "when is my meeting on Tuesday", "what is my son's name", "who is my son", "where is my son",
            "what is my car number", "what is my landlord's number", "remember that my locker is 18 and remind me at 5"))
            assertNull(s, say(s))
        assertTrue(say("when is my Monday meeting")!!.contains("my Monday meeting is at 9"))
        assertTrue(say("who is my landlord")!!.contains("Mr Sharma")); assertTrue(say("where is my car")!!.contains("garage"))
        assertTrue(say("what is Rahul's number")!!.contains("9811122233"))
        assertNull("a person is not their number", say("forget about Rahul")); assertEquals(6, active().size)
        assertEquals("Forgotten and deleted: \"Rahul's number is 9811122233\".", say("forget about Rahul's number"))
    }

    @Test fun `review 6 - more secrets`() = runBlocking {
        for (s in listOf("my atm pin is four eight two one", "मेरा पिन चार आठ दो एक है", "my phone lock is 1478", "my door lock is 2580", "the safe is 24-36-12",
            "the wifi key is sunshine123", "gmail pw is Rahul@123", "my email pswd is tiger99", "my username is rahul99", "HDFC is 50100123456",
            "my savings is 30012345678", "my DL is KA0120110012345", "my UAN is 100123456789", "my ssn is 123-45-6789", "my sim puk is 12345678",
            "card expiry is 08/29", "my c v v is 123", "paytm is 1234", "gpay is 482193", "my recovery words are apple banana cherry", "mother's maiden name is Kapoor"))
            assertEquals(s, LivingMemory.SECRET_REFUSAL, say("remember that $s"))
        assertFalse(LivingMemory.isSecret("9".repeat(5_000)).not())
        assertEquals(0, db.memoryDao().getByTypeList(LivingMemory.TYPE).size)
    }

    @Test fun `a remembered fact about a day appears in Your day on that day and the day before`() = runBlocking {
        say("remember that Rahul's flight lands Friday 6pm", at(14, 9))     // told Saturday → Friday 20 Nov
        val facts = memory.facts()
        assertEquals(LocalDate.of(2026, 11, 20), LivingMemory.dated(facts, zone, LocalDate.of(2026, 11, 16)).single().second)
        fun brief(day: Int) = DayBrief.compose(DayBrief.Kind.DAY, DayBrief.Inputs(at(day, 8), zone, emptyList(), emptyList(), emptyList(), emptyList(), null,
            LivingMemory.dated(facts, zone, LocalDate.of(2026, 11, 16)).map { (f, d) -> DayBrief.Remembered(f.text, d, f.toldAt) }))
        assertFalse(brief(18).text.contains("You asked me to remember"))
        assertTrue(brief(19).text.contains("You asked me to remember\n• \"Rahul's flight lands Friday 6pm\" — tomorrow  (you told me Sat 9:00 AM)"))
        assertTrue(brief(20).text.contains("• \"Rahul's flight lands Friday 6pm\" — today"))
        assertEquals("Here's your day. Nothing more is on your calendar or reminders today. You asked me to remember 1 thing for today. The full brief is on screen.", brief(20).spoken)
        assertFalse(brief(21).text.contains("You asked me to remember"))
    }

    @Test fun `stored facts survive a round trip and a corrupt row is skipped, not crashed on`() {
        val f = LivingMemory.Fact(7, "Rahul's flight lands \"Friday\" 6pm; gate 4|B", 123L, LivingMemory.Status.REPLACED, "earlier text")
        assertEquals(f, LivingMemory.decode(7, LivingMemory.encode(f)))
        for (bad in listOf(null, "", "garbage", "v2\u001FACTIVE\u001F1\u001F\u001Fx", "v1\u001FNOPE\u001F1\u001F\u001Fx", "v1\u001FACTIVE\u001Fabc\u001F\u001Fx"))
            assertNull(LivingMemory.decode(1, bad))
    }

    @Test fun `the morning brief arrives once a day, in the morning, only when it has something to say`() {
        fun due(h: Int, last: Int = 0, enabled: Boolean = true, quiet: Boolean = false) =
            MorningBrief.due(at(16, h), zone, last, enabled, quiet).first
        assertFalse(due(6)); assertTrue(due(7)); assertTrue(due(11))
        // 2026-12-22 catch-up: a missed morning brief still arrives the same day (marked late),
        // never in the evening.
        assertTrue("late catch-up afternoon", due(12)); assertTrue(due(15))
        assertFalse("no evening brief", due(21))
        assertFalse("catch-up respects quiet hours and enable too", due(12, quiet = true))
        assertFalse("already sent today", due(8, last = MorningBrief.dayStamp(at(16, 7), zone)))
        assertTrue("a new day", due(8, last = MorningBrief.dayStamp(at(15, 8), zone)))
        assertFalse(due(8, enabled = false))
        val empty = DayBrief.compose(DayBrief.Kind.DAY, DayBrief.Inputs(mon, zone, emptyList(), emptyList(), emptyList(), emptyList()))
        assertFalse(MorningBrief.worthPosting(empty))
        val full = DayBrief.compose(DayBrief.Kind.DAY, DayBrief.Inputs(mon, zone, emptyList(), listOf(DayBrief.Reminder("call the plumber", at(16, 17))), emptyList(), emptyList()))
        assertTrue(MorningBrief.worthPosting(full))
        assertEquals("You have 1 thing on today.", MorningBrief.notificationText(full))
        assertTrue("late brief is marked late",
            MorningBrief.notificationText(full, sentLate = true).startsWith("Your morning brief, sent late."))
    }

    @Test fun `the owner can move the morning brief window - defaults survive corrupt settings`() {
        fun due(h: Int, from: Int, until: Int) = MorningBrief.due(at(16, h), zone, 0, true, false, from, until).first
        // A 5..9 window: due at 5 and 8 inside, late catch-up after 9 (until+6), not at 4.
        assertTrue(due(5, 5, 9)); assertTrue(due(8, 5, 9))
        assertFalse(due(4, 5, 9)); assertTrue("late catch-up", due(9, 5, 9)); assertTrue(due(14, 5, 9))
        assertFalse("catch-up ends at window+6", due(16, 5, 9))
        // Defaults unchanged: with no override the shipped 7..12 window applies exactly as before,
        // with the same-day catch-up after noon until 18.
        assertTrue(due(7, 7, 12)); assertTrue(due(11, 7, 12)); assertFalse(due(6, 7, 12))
        assertTrue("default-window catch-up", due(13, 7, 12)); assertFalse("no evening", due(21, 7, 12))
        // DEFENSIVE: out-of-range or inverted windows fall back to 7..12, never disable the brief.
        assertTrue("negative from falls back", due(7, -1, 12)); assertFalse("negative from -> default", due(6, -1, 12))
        // Final review P2-10: the clamp applies to CATCH-UP (never past local 23:00); a user
        // window that legally covers 23:00 still fires inside its own window.
        assertTrue("catch-up by 22:00", due(22, 20, 24))
        assertTrue("in-window hour 23 is legal", due(23, 20, 24))
        assertFalse("until>24 falls back to noon", due(23, 20, 25))
        assertFalse("inverted window falls back", due(5, 9, 5))
        // AssistantPrefs round-trips the configured window and clamps corrupt stores.
        val custom = com.unoone.agent.assistant.AssistantPrefs.decode(
            "{\"briefFromHour\":5,\"briefUntilHour\":9}")
        assertEquals(5, custom.briefFromHour); assertEquals(9, custom.briefUntilHour)
        val corrupt = com.unoone.agent.assistant.AssistantPrefs.decode(
            "{\"briefFromHour\":99,\"briefUntilHour\":-3}")
        assertEquals(7, corrupt.briefFromHour); assertEquals(12, corrupt.briefUntilHour)
        val inverted = com.unoone.agent.assistant.AssistantPrefs.decode(
            "{\"briefFromHour\":9,\"briefUntilHour\":5}")
        assertEquals(7, inverted.briefFromHour); assertEquals(12, inverted.briefUntilHour)
    }
}
