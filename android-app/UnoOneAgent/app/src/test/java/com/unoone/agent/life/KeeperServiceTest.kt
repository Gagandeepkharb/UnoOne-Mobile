package com.unoone.agent.life

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkManager
import androidx.work.impl.TestWorkManagerImpl
import androidx.work.impl.WorkManagerImpl
import androidx.work.impl.close
import androidx.work.impl.utils.taskexecutor.WorkManagerTaskExecutor
import com.unoone.agent.organizer.ReminderRuntime
import com.unoone.agent.storage.db.UnoOneDatabase
import com.unoone.agent.storage.entity.LocalReminderEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.ZoneOffset

/** The Keeper end to end: real Room, the real reminder engine and note store, real WorkManager for this sandbox. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class KeeperServiceTest {
    private lateinit var workManager: WorkManagerImpl
    private lateinit var db: UnoOneDatabase
    private lateinit var keeper: KeeperService
    private var access = true
    private var canShow = Keeper.Show.OK
    private val savedNotes = mutableListOf<Long>()

    @Before fun setUp() {
        ReminderRuntime.resetForTests()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val configuration = Configuration.Builder().build()
        workManager = TestWorkManagerImpl(context, configuration, WorkManagerTaskExecutor(configuration.taskExecutor))
        WorkManagerImpl.setDelegate(workManager)
        WorkManager.getInstance(context)
        db = Room.inMemoryDatabaseBuilder(context, UnoOneDatabase::class.java).allowMainThreadQueries().build()
        keeper = KeeperService(context, db, onNoteSaved = { savedNotes += it }, accessGranted = { access }, show = { canShow }, zone = { ZoneOffset.UTC })
    }
    @After fun tearDown() {
        db.close()
        ReminderRuntime.resetForTests()
        WorkManagerImpl.setDelegate(null)
        if (::workManager.isInitialized) workManager.close()
    }

    private fun say(text: String) = runBlocking { keeper.handle(text) }
    private fun rows() = runBlocking { db.localReminderDao().snapshot() }
    private fun now() = System.currentTimeMillis()
    private fun minutesAway(r: LocalReminderEntity) = (r.dueAt - now()) / 60_000.0

    @Test fun `saved memory and timed and event reminders survive reopening the database`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "keeper-reopen-${java.util.UUID.randomUUID()}.db"
        fun open() = Room.databaseBuilder(context, UnoOneDatabase::class.java, name).allowMainThreadQueries().build()
        suspend fun withStore(action: suspend (UnoOneDatabase) -> Unit) {
            val store = open()
            try { action(store) } finally { store.close() }
        }
        fun service(store: UnoOneDatabase) = KeeperService(context, store, accessGranted = { true },
            show = { Keeper.Show.OK }, zone = { ZoneOffset.UTC })
        val fact = "My bicycle is green"
        withStore { store ->
            val first = service(store)
            assertEquals(LivingMemoryService.Kept.KEPT, LivingMemoryService(store.memoryDao()).keep(fact, now()))
            first.handle("remind me to check the oven in 20 minutes")
            first.handle("remind me when Rahul messages to ask about the rent")
        }
        withStore { store ->
            val restored = service(store)
            assertEquals(fact, LivingMemoryService(store.memoryDao()).facts().single().text)
            assertEquals("check the oven", store.localReminderDao().snapshot().single().title)
            assertEquals(1, restored.waiting().size)
            restored.onSignal("com.whatsapp", "Rahul", "hello", now())
            assertEquals(2, store.localReminderDao().snapshot().size)
            assertTrue(restored.waiting().isEmpty())
        }
    }

    @Test fun `repeated startup keeps one pending WhatsApp slot with the same id`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        fun pending() = workManager.getWorkInfosByTag(SelfDigestWorker::class.java.name).get()
            .filterNot { it.state.isFinished }.single().id
        SelfDigestWorker.schedule(context)
        val first = pending()
        SelfDigestWorker.schedule(context)
        assertEquals(first, pending())
        assertTrue(SelfDigestWorker.SETUP_TEXT.contains("8 AM and 8 PM"))
    }

    @Test fun `a reminder said in one sentence is saved exactly, said back, and can be undone`() {
        val reply = say("remind me to check the oven in 20 minutes")!!
        assertTrue(reply, reply.startsWith("I'll remind you today at ") || reply.startsWith("I'll remind you tomorrow at "))
        assertTrue(reply, reply.contains("\"check the oven\"") && reply.endsWith("Say \"cancel that\" to undo."))
        val row = rows().single()
        assertEquals("check the oven", row.title); assertEquals("READY", row.state); assertEquals("NONE", row.recurrence)
        assertTrue("${minutesAway(row)}", minutesAway(row) in 18.5..20.1)
        assertEquals("Cancelled: \"check the oven\".", say("cancel that"))
        assertTrue(rows().isEmpty())
        assertNull("nothing left to undo: the sentence is not the Keeper's", say("cancel that"))
        say("remind me every day at 8am to take vitamins")
        assertEquals("DAILY", rows().single().recurrence)
    }

    @Test fun `with no time it asks once, and only a bare time is taken as the answer`() {
        assertEquals(Keeper.ASK_WHEN, say("remind me to call the bank"))
        assertTrue(rows().isEmpty())
        val saved = say("in 45 minutes")!!
        assertTrue(saved, saved.contains("\"call the bank\""))
        assertTrue(minutesAway(rows().single()) in 43.5..45.1)

        assertEquals(Keeper.ASK_WHEN, say("remind me to water the plants"))
        keeper.conversationMoved("what's the weather")   // another lane answered something else
        assertNull("the question was dropped; a later bare time belongs to nobody", say("in 45 minutes"))
        assertEquals(1, rows().size)

        assertEquals(Keeper.ASK_WHEN, say("remind me to water the plants"))
        keeper.conversationMoved("in 30 minutes")        // the answer itself passes through the same hook
        assertNotNull(say("in 30 minutes"))
        assertEquals(2, rows().size)
    }

    @Test fun `what it cannot do is said, and nothing is saved`() {
        assertEquals(Keeper.ASK_WHAT, say("remind me"))
        assertEquals(Keeper.ASK_WHAT, say("remind me tomorrow at 5pm"))
        assertTrue(say("remind me every other day to water the plants")!!.contains("Nothing was saved"))
        assertTrue(say("remind me to buy bread when I reach home")!!.contains("cannot see"))
        assertEquals(Keeper.PAST, say("remind me on 1/1/2020 at 9am to file taxes"))
        assertTrue(rows().isEmpty())
        canShow = Keeper.Show.NOTIFICATIONS_OFF
        assertTrue("saved, but never promised to be shown", say("remind me in 10 minutes to stand up")!!.contains("cannot show it"))
        canShow = Keeper.Show.OK
        val before = rows().size
        for (s in listOf("remind me tomorrow 7 call mom", "remind me fri at 5pm to call", "remind me every saturday and sunday at 7 to run", "remind me 10 minutes before the 6pm meeting"))
            assertEquals(s, Keeper.UNSURE, say(s))
        assertEquals(LivingMemory.SECRET_REFUSAL, say("remind me tomorrow at 9am that my ATM pin is 4821"))
        assertEquals("nothing was saved from any of them", before, rows().size)
    }

    @Test fun `a reminder tied to a message waits, fires once, and only for that person`() = runBlocking {
        val reply = say("remind me when Rahul messages to ask about the rent")!!
        assertEquals("I'll remind you when Rahul messages you: \"ask about the rent\". Say \"cancel that\" to undo.", reply)
        assertTrue(rows().isEmpty()); assertEquals(1, keeper.waiting().size)
        keeper.onSignal("com.whatsapp", "Priya", "hello", now())
        keeper.onSignal("com.whatsapp", "Family: Rahul", "hello all", now())
        keeper.onSignal("com.whatsapp", "Rahul Verma (2 messages)", "", now() - 1)
        assertEquals("first name matches a one-word name", 1, rows().size)
        val row = rows().single()
        assertEquals("ask about the rent — Rahul Verma messaged", row.title)
        assertTrue("due at once", minutesAway(row) in -0.1..0.2)
        assertTrue(keeper.waiting().isEmpty())
        keeper.onSignal("com.whatsapp", "Rahul Verma", "again", now())
        assertEquals("it does not fire twice", 1, rows().size)

        access = false
        assertTrue(say("remind me to pay the maid when my salary comes")!!.contains("notification access"))
        access = true
        keeper.onSignal("com.whatsapp", "Rahul", "Rs.500 credited to you bro", now())           // a person, not a bank
        keeper.onSignal("com.google.android.apps.messaging", "AD-HDFCBK", "Rs.500 debited from A/c XX12", now())
        assertEquals(1, rows().size)
        keeper.onSignal("com.google.android.apps.messaging", "AD-HDFCBK", "Rs.52,000.00 credited to A/c XX12 by NEFT", now())
        assertTrue(rows().any { it.title == "pay the maid — a message says money came in" })

        say("remind me to set the alarm when I plug in the charger"); say("remind me to call Amma when I next unlock my phone")
        assertEquals(2, keeper.waiting().size)
        keeper.onCharging()
        assertTrue(rows().any { it.title.startsWith("set the alarm — ") }); assertEquals(1, keeper.waiting().size)
        assertEquals("Cancelled: \"call Amma\".", say("cancel the reminder to call Amma"))
        keeper.onUnlock()
        assertFalse(rows().any { it.title.startsWith("call Amma") })
    }

    @Test fun `a bill reminder closes itself when the payment message arrives, and says who closed it`() = runBlocking {
        say("remind me tomorrow at 10am to pay the electricity bill"); say("remind me tomorrow at 11am to pay the broadband bill"); say("remind me tomorrow at noon to call the electrician")
        keeper.onSignal("com.whatsapp", "Rahul", "I paid the electricity bill, payment successful", now())                // a friend saying so closes nothing
        assertTrue(rows().all { it.state == "READY" })
        keeper.onSignal("com.google.android.apps.messaging", "AD-BESCOM", "Payment of Rs.1,240 received for your electricity bill. Thank you.", now())
        val byTitle = rows().associateBy { it.title }
        assertEquals("DONE", byTitle.getValue("pay the electricity bill").state)
        assertTrue(byTitle.getValue("pay the electricity bill").outcome.startsWith("Closed by UnoOne, not by you"))
        assertNull("only the owner's own Done counts as theirs", byTitle.getValue("pay the electricity bill").completedAt)
        assertEquals("READY", byTitle.getValue("pay the broadband bill").state)
        assertEquals("READY", byTitle.getValue("call the electrician").state)
    }

    @Test fun `list, done, snooze and cancel by the owner's own words`() = runBlocking {
        assertEquals(Keeper.NO_REMINDERS, say("what are my reminders"))
        say("remind me tomorrow at 10am to pay the electricity bill"); say("remind me tomorrow at 11am to pay the broadband bill")
        say("remind me when Rahul messages to ask about the rent")
        val list = say("what are my reminders")!!
        assertTrue(list, list.contains("Coming up: tomorrow at 10:00 AM — \"pay the electricity bill\"; tomorrow at 11:00 AM — \"pay the broadband bill\"."))
        assertTrue(list, list.contains("Waiting: when Rahul messages you — \"ask about the rent\"."))
        assertTrue(say("mark the bill as done")!!.startsWith("Which one?"))
        assertEquals("Done: \"pay the broadband bill\".", say("mark broadband as done"))
        assertEquals("DONE", rows().first { it.title.contains("broadband") }.state)
        assertNull("no reminder was just shown, so a bare \"done\" is not the Keeper's", say("done"))
        assertNull(say("snooze"))
        assertNull("ordinary speech that matches no reminder is left alone", say("done with the dishes"))

        // A reminder that was shown a minute ago.
        val t = now()
        db.localReminderDao().insert(LocalReminderEntity("shown", "call the bank", t - 60_000, "UTC", "2026-11-17", "09:00", "NONE", state = "NOTIFIED",
            createdAt = t - 3_600_000, updatedAt = t - 60_000, notifiedAt = t - 60_000))
        val later = say("snooze for 1 hour")!!
        assertTrue(later, later.startsWith("I'll remind you again ") && later.endsWith(": \"call the bank\"."))
        val snoozed = db.localReminderDao().get("shown")!!
        assertEquals("READY", snoozed.state); assertTrue(minutesAway(snoozed) in 58.5..60.1)
        assertEquals("Cancelled: \"pay the electricity bill\".", say("cancel the reminder for electricity"))
        assertEquals("CANCELLED", rows().first { it.title.contains("electricity") }.state)
        assertEquals(Keeper.NOTHING_TO_MARK, say("cancel the reminder for the dentist"))

        db.localReminderDao().insert(LocalReminderEntity("shown2", "take medicine", t - 30_000, "UTC", "2026-11-17", "09:00", "DAILY", state = "NOTIFIED",
            createdAt = t - 3_600_000, updatedAt = t - 30_000, notifiedAt = t - 30_000))
        val done = say("done")!!
        assertTrue(done, done.startsWith("Done: \"take medicine\". Next one "))
    }

    @Test fun `a reminder that was not shown on time is reported, not hidden`() = runBlocking {
        val t = now()
        db.localReminderDao().insert(LocalReminderEntity("late", "call the bank", t - 20 * 60_000, "UTC", "2026-11-17", "09:00", "NONE", createdAt = t - 3_600_000, updatedAt = t - 3_600_000))
        db.localReminderDao().insert(LocalReminderEntity("shownLate", "send the report", t - 40 * 60_000, "UTC", "2026-11-17", "09:00", "NONE", state = "NOTIFIED",
            createdAt = t - 3_600_000, updatedAt = t - 5 * 60_000, notifiedAt = t - 5 * 60_000))
        db.localReminderDao().insert(LocalReminderEntity("fine", "stretch", t - 10 * 60_000, "UTC", "2026-11-17", "09:00", "NONE", state = "NOTIFIED",
            createdAt = t - 3_600_000, updatedAt = t - 10 * 60_000 + 500, notifiedAt = t - 10 * 60_000 + 500))
        val missed = keeper.missed()
        assertEquals(2, missed.size)
        assertTrue(missed.toString(), missed.any { it.startsWith("\"call the bank\" was due ") && it.endsWith("has not been shown yet.") })
        assertTrue(missed.toString(), missed.any { it.startsWith("\"send the report\" was due ") && it.endsWith("was shown 35 minutes late.") })
    }

    @Test fun `review 12 - old messages, false receipts, a second Done and a locked voice change nothing`() = runBlocking {
        say("remind me when Rahul messages to ask about the rent")
        keeper.onSignal("com.whatsapp", "Rahul", "sent an hour ago, still in the shade", now() - 60 * 60_000)
        keeper.onSignal("com.whatsapp", "Rahul", "Incoming voice call", now())
        keeper.onSignal("com.whatsapp", "Rahul Birthday Plan", "hello", now())
        assertTrue("an old message, a call and a group fire nothing", rows().isEmpty()); assertEquals(1, keeper.waiting().size)
        assertEquals("Cancelled: \"ask about the rent\".", keeper.cancelWaiting(keeper.waiting().single().id))

        say("remind me tomorrow at 10am to pay the electricity bill"); say("remind me tomorrow at 11am to collect rent from the tenant")
        for (text in listOf("Your electricity bill of Rs 1,240 is due on 20 Nov. Please ignore if already paid.", "Payment failed. Rs 1,200 for your electricity bill was not debited.",
            "Rs 1,240 for electricity bill will be debited on 20 Nov.", "Rs 300 debited at SWIGGY. Get instant personal loan for your electricity bill", "Payment of Rs.9,000 received towards rent. Thank you."))
            keeper.onSignal("com.google.android.apps.messaging", "AD-BESCOM", text, now())
        assertTrue("none of these is a receipt for a bill the owner set out to pay", rows().all { it.state == "READY" })

        // A repeating reminder, shown a minute ago and already answered on the notification: "done" in words must not skip tomorrow's.
        val t = now()
        db.localReminderDao().insert(LocalReminderEntity("daily", "take medicine", t + 23 * 3_600_000, "UTC", "2026-11-17", "09:00", "DAILY", state = "READY",
            createdAt = t - 3_600_000, updatedAt = t - 30_000, notifiedAt = t - 60_000, completedAt = t - 30_000))
        assertNull("it was already answered, so a bare done has nothing to act on", say("done"))
        assertTrue(keeper.markDone(db.localReminderDao().get("daily")!!).contains("already marked done"))
        assertTrue("tomorrow's is still tomorrow's", (db.localReminderDao().get("daily")!!.dueAt - t) < 24 * 3_600_000)

        // Voice lock: hearing is allowed, changing is not; a short word with nothing to act on is left alone.
        fun locked(text: String) = runBlocking { keeper.handle(text, voiceLocked = true) }
        val n = rows().size
        assertEquals(Keeper.VOICE_LOCKED, locked("remind me in 10 minutes to stand up")); assertEquals(Keeper.VOICE_LOCKED, locked("note that the gate is open"))
        assertEquals(Keeper.VOICE_LOCKED, locked("cancel the reminder for electricity"))
        keeper.forgetLastMade("something else was said")
        assertNull(locked("done")); assertNull(locked("later")); assertNull(locked("never mind"))
        assertTrue(locked("what are my reminders")!!.contains("pay the electricity bill"))
        assertEquals(n, rows().size)

        // "cancel that" undoes only the thing just made.
        say("remind me in 30 minutes to check the oven")
        keeper.forgetLastMade("what's the weather")
        assertNull(say("cancel that"))
        assertTrue(rows().any { it.title == "check the oven" })
    }

    @Test fun `review 12 - a note that holds a secret is never read out or given to the brain, however it got there`() = runBlocking {
        db.noteDao().insert(com.unoone.agent.storage.entity.NoteEntity(title = "bank", content = "HDFC netbanking password is Xyz@123 for the savings account"))
        db.noteDao().insert(com.unoone.agent.storage.entity.NoteEntity(title = "bank", content = "HDFC branch manager is Mr Rao, visit before 3pm"))
        val found = say("what did I note about HDFC")!!
        assertTrue(found, found.contains("Mr Rao") && !found.contains("Xyz@123"))
        assertTrue(keeper.notesFor("what is my HDFC netbanking password").none { it.contains("Xyz@123") })
    }

    @Test fun `notes are kept word for word, found by their own words, and never hold a secret`() = runBlocking {
        assertEquals("Noted: \"the plumber quoted 4,500 for the kitchen tap\".", say("note that the plumber quoted 4,500 for the kitchen tap"))
        say("note that the car insurance is with Acko, policy ends in June")
        assertEquals(2, savedNotes.size)
        val found = say("what did I note about the plumber?")!!
        assertTrue(found, found.startsWith("From your notes —\n") && found.endsWith(": \"the plumber quoted 4,500 for the kitchen tap\""))
        assertEquals("I have no note about \"the dentist\".", say("what did I note about the dentist"))
        assertEquals(LivingMemory.SECRET_REFUSAL, say("note that my ATM pin is 4821"))
        assertEquals(2, db.noteDao().allOnce().size)
        // The same notes are what the brain may answer from.
        val grounding = keeper.notesFor("how much did the plumber quote")
        assertTrue(grounding.toString(), grounding.any { it.contains("plumber quoted 4,500") })
        assertTrue(keeper.notesFor("what is the capital of France").isEmpty())
    }
}
