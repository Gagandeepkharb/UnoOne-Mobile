package com.unoone.agent.life

import com.unoone.agent.life.Keeper.Ask
import com.unoone.agent.life.Keeper.Trigger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeeperTest {
    private fun p(s: String) = Keeper.parse(s)

    @Test fun `reminders, in the ways people say them`() {
        assertEquals(Ask.Remind("to call the bank tomorrow at 5"), p("remind me to call the bank tomorrow at 5"))
        assertEquals(Ask.Remind("at 6pm to buy milk"), p("Please remind me at 6pm to buy milk"))
        assertEquals(Ask.Remind("for tomorrow 9am: dentist"), p("set a reminder for tomorrow 9am: dentist"))
        assertEquals(Ask.Remind(""), p("remind me"))
        assertEquals(Ask.Remind("kal subah 8 baje doctor ko call karna"), p("kal subah 8 baje doctor ko call karna yaad dilana"))
        assertEquals(Ask.Remind("doodh lana aaj shaam"), p("mujhe yaad dila dena ki doodh lana aaj shaam"))
        assertNull("the older exact form keeps its own workflow", p("remind me to pay rent on 2026-12-01 at 09:00"))
    }

    @Test fun `reminders tied to what the phone can see`() {
        assertEquals(Ask.RemindWhen("ask about the rent", Trigger.MessageFrom("Rahul")), p("remind me when Rahul messages to ask about the rent"))
        assertEquals(Ask.RemindWhen("ask about the rent", Trigger.MessageFrom("Rahul")), p("remind me to ask about the rent when Rahul messages"))
        assertEquals(Ask.RemindWhen("send the invoice", Trigger.MessageFrom("Priya Sharma")), p("remind me to send the invoice when I get a message from Priya Sharma"))
        assertEquals(Ask.RemindWhen("pay the maid", Trigger.MoneyIn), p("remind me to pay the maid when my salary comes"))
        assertEquals(Ask.RemindWhen("transfer the rent", Trigger.MoneyIn), p("remind me once I get paid to transfer the rent"))
        assertEquals(Ask.RemindWhen("set the alarm", Trigger.Charging), p("remind me to set the alarm when I plug in the charger"))
        assertEquals(Ask.RemindWhen("call Amma", Trigger.Unlock), p("remind me to call Amma when I next unlock my phone"))
        assertTrue(p("remind me to buy bread when I reach home") is Ask.CannotTell)
        assertTrue(p("remind me to stretch when the meeting ends") is Ask.CannotTell)
        assertTrue("a call cannot be seen without the call log", p("remind me to say thanks when Mom calls") is Ask.CannotTell)
        assertEquals(Ask.RemindWhen("call Amma", Trigger.Unlock), p("remind me to call Amma when I next unlock"))
        assertEquals(Ask.ListReminders, p("do I have any reminders for tomorrow?"))
        assertTrue("\"when someone messages\" names nobody", p("remind me when someone messages to check the phone") is Ask.Remind)
        assertTrue(Keeper.cannotTell("when I reach home").contains("cannot see"))
    }

    @Test fun `notes, lists and the short words`() {
        assertEquals(Ask.Note("the plumber quoted 4,500"), p("note that the plumber quoted 4,500"))
        assertEquals(Ask.Note("buy filter for the RO"), p("write this down: buy filter for the RO"))
        assertEquals(Ask.Note("gate code changes on Friday"), p("note kar lo ki gate code changes on Friday"))
        assertEquals(Ask.FindNotes("the plumber"), p("what did I note about the plumber?"))
        assertEquals(Ask.FindNotes("warranty"), p("What do my notes say about warranty"))
        for (s in listOf("what are my reminders", "show my reminders", "any reminders?", "list reminders", "what reminders do I have", "mere reminders batao"))
            assertEquals(s, Ask.ListReminders, p(s))
        for (s in listOf("done", "Done.", "did it", "ho gaya")) assertEquals(s, Ask.Done(""), p(s))
        assertEquals(Ask.Done("electricity bill"), p("mark the electricity bill as done"))
        assertEquals(Ask.Done("bank call"), p("done with the bank call"))
        assertEquals(Ask.Snooze(""), p("snooze")); assertEquals(Ask.Snooze("1 hour"), p("snooze for 1 hour"))
        assertEquals(Ask.Snooze("10 minutes"), p("remind me again in 10 minutes"))
        assertEquals(Ask.Snooze("later"), p("remind me later")); assertEquals(Ask.Snooze("later"), p("later")); assertEquals(Ask.Snooze(""), p("not now"))
        assertEquals(Ask.Snooze("tomorrow"), p("snooze tomorrow"))
        assertEquals("more than a time after it: a new reminder, not a snooze", Ask.Remind("again tomorrow to call mom"), p("remind me again tomorrow to call mom"))
        assertEquals(Ask.Cancel(""), p("cancel that")); assertEquals(Ask.Cancel(""), p("never mind"))
        assertEquals(Ask.Cancel("the dentist"), p("cancel the reminder for the dentist"))
    }

    @Test fun `everything else is left to the rest of UnoOne`() {
        for (s in listOf("what's the weather", "open the camera", "create a note buy milk", "search my notes for plumber", "remember that my locker is 14",
            "stop reminding me about the invoice", "don't remind me about the invoice", "is the laundry done", "I have done my homework", "reminders are useful",
            "noted", "note", "what is a reminder", "call Rahul", "", "x".repeat(600), "tell me later about cricket", "cancel my order", "delete that file",
            // review 12: ordinary speech and questions
            "Later, can you check the weather?", "not now please play music", "laterally speaking", "snooze the alarm", "later today I have a meeting",
            "could you remind me how to reset my password by tomorrow?", "remind me what is the capital of France", "remind me how to tie a tie", "reminder app is not working",
            "reminders", "write down a poem for me", "jot down some ideas for my blog", "Note that I'm not asking for advice, what is 2+2?", "Rahul ko yaad dila do ki meeting hai",
            "remind me why we moved the meeting"))
            assertNull(s, p(s))
    }

    @Test fun `a reminder is found by the owner's own words, and never guessed`() {
        val titles = listOf("call the bank about the card", "pay electricity bill", "pay broadband bill", "book train tickets")
        fun m(q: String) = Keeper.matching(q, titles) { it }
        assertEquals(listOf("call the bank about the card"), m("the bank call"))
        assertEquals(listOf("pay electricity bill"), m("electricity"))
        assertEquals(2, m("bill").size)
        assertEquals(listOf("book train tickets"), m("train ticket"))
        assertTrue(m("dentist").isEmpty())
        assertTrue("words that say nothing match nothing", m("the reminder").isEmpty())
        assertTrue(Keeper.isPayment("pay electricity bill")); assertTrue(Keeper.isPayment("recharge the phone")); assertFalse(Keeper.isPayment("call the bank"))
    }

    @Test fun `who sent it, and whether money came in`() {
        assertTrue(KeeperService.sameSender("Rahul", "rahul")); assertTrue(KeeperService.sameSender("Rahul Sharma", "Rahul"))
        assertTrue(KeeperService.sameSender("Rahul Sharma", "rahul sharma"))
        assertFalse(KeeperService.sameSender("Rahul Verma", "Rahul Sharma")); assertFalse(KeeperService.sameSender("Family: Rahul", "Rahul"))
        assertFalse(KeeperService.sameSender("Rahulkumar", "Rahul")); assertFalse(KeeperService.sameSender("", "Rahul"))
        assertTrue(KeeperService.isMoneyIn("Rs.52,000.00 credited to A/c XX1234 on 30-Nov-26 by NEFT. Avl Bal Rs.61,220.10"))
        assertTrue(KeeperService.isMoneyIn("INR 1,200 received from RAHUL via UPI. Ref 4455"))
        assertTrue("a bank's standing warning is not a code", KeeperService.isMoneyIn("Salary of Rs.52,000 credited to A/c XX1234. Never share OTP with anyone."))
        for (s in listOf("We have received your payment of Rs 499", "Rs 10 cashback credited to your wallet", "Your order has been received. Total Rs 499", "You received ₹100 bonus!",
            "Rs 500 credited as reward points"))
            assertFalse(s, KeeperService.isMoneyIn(s))
        for (t in listOf("Rahul @ Family", "Rahul Birthday Plan", "Rahul & Priya", "Rahul, Priya")) assertFalse(t, KeeperService.sameSender(t, "Rahul"))
        assertTrue(KeeperService.sameBusiness("AD-HDFCBK", "HDFC")); assertTrue(KeeperService.sameBusiness("Amazon", "amazon")); assertFalse(KeeperService.sameBusiness("AD-ICICIB", "HDFC"))
        assertFalse("too short to mean a business", KeeperService.sameBusiness("AD-SBIINB", "SBI"))
        assertTrue(Keeper.isPayment("pay the rent")); assertFalse("the owner is not the one paying", Keeper.isPayment("collect rent from the tenant")); assertFalse(Keeper.isPayment("check the electricity bill"))
        for (s in listOf("Rs.500 debited from A/c XX1234", "Your OTP is 445566. Rs.500 will be credited", "Get Rs.5000 cashback offer credited instantly! Apply now",
            "Payment of Rs.999 is due on 20 Nov", "Refund of Rs.300 failed", "Salary day sale is here", "You are eligible for a loan of Rs.2,00,000 credited in minutes"))
            assertFalse(s, KeeperService.isMoneyIn(s))
    }

    @Test fun `what UnoOne says back is exact`() {
        val now = java.time.LocalDateTime.of(2026, 11, 17, 14, 45)
        assertEquals("I'll remind you tomorrow at 5:00 PM: \"call the bank\". Say \"cancel that\" to undo.",
            Keeper.saved("call the bank", now.plusDays(1).withHour(17).withMinute(0), now, WhenParser.Repeat.NONE, emptyList(), Keeper.Show.OK))
        val assumed = Keeper.saved("call the bank", now.withHour(17).withMinute(0), now, WhenParser.Repeat.NONE, listOf("5 → 5:00 PM"), Keeper.Show.OK)
        assertTrue(assumed, assumed.contains("I took 5 → 5:00 PM."))
        assertTrue(Keeper.saved("yoga", now.withHour(18).withMinute(0), now, WhenParser.Repeat.WEEKLY, emptyList(), Keeper.Show.OK).contains("then every Tuesday"))
        fun cannot(show: Keeper.Show) = Keeper.saved("x", now.plusHours(1), now, WhenParser.Repeat.NONE, emptyList(), show)
        assertTrue("a reminder that cannot be shown is never promised", cannot(Keeper.Show.NOTIFICATIONS_OFF).contains("cannot show it"))
        assertTrue("…and the reason given is the real one", cannot(Keeper.Show.PAUSED).contains("You paused reminders") && !cannot(Keeper.Show.PAUSED).contains("Notifications are off"))
        assertTrue(cannot(Keeper.Show.UNOONE_OFF).contains("switched off"))
        assertEquals("I'll remind you when Rahul messages you: \"ask about the rent\". Say \"cancel that\" to undo.", Keeper.savedWhen("ask about the rent", Trigger.MessageFrom("Rahul")))
    }
}
