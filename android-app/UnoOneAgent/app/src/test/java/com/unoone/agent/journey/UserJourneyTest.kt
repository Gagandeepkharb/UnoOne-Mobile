package com.unoone.agent.journey

import androidx.room.Room
import com.unoone.agent.AgentOrchestrator
import com.unoone.agent.core.model.InputType
import com.unoone.agent.storage.db.UnoOneDatabase
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A to Z through the REAL orchestrator the way an owner types, with NO brain loaded (the phone's
 * LIMITED state): what is on screen after each request, what ends up in notes, and which thread
 * the turns land in. Each assertion pins a defect this journey found on the unmodified tree.
 * Speech output is not initialised in this fixture, so a trailing "voiceModule" error step after
 * a spoken reply is a fixture artefact and is ignored; it is not a product behaviour.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UserJourneyTest {
    private lateinit var fixture: com.unoone.agent.task.NativeTaskFixture
    private lateinit var db: UnoOneDatabase
    private lateinit var orchestrator: AgentOrchestrator
    @Before fun setUp() {
        fixture = com.unoone.agent.task.NativeTaskFixture()
        com.unoone.agent.core.runtime.AgentRuntimeGate.setEnabled(true)
        db = Room.inMemoryDatabaseBuilder(fixture.context, UnoOneDatabase::class.java).allowMainThreadQueries().build()
        orchestrator = AgentOrchestrator(context = fixture.context, noteDao = db.noteDao(), actionLogDao = db.actionLogDao(),
            memoryDao = db.memoryDao(), skillDao = db.skillDao(), conversationDao = db.conversationTurnDao())
        runBlocking { orchestrator.ensureTaskScopesReady() }
        orchestrator.activeThreadIdProvider = { "journey" }
        val myDay = com.unoone.agent.life.MyDayService(fixture.context, db)
        orchestrator.myDayProvider = { kind -> myDay.brief(kind) }
        orchestrator.promiseDismissProvider = { text -> myDay.dismissPromise(text) }
        val guard = com.unoone.agent.safetyguard.SafetyGuard()
        val living = com.unoone.agent.life.LivingMemoryService(db.memoryDao())
        orchestrator.livingMemoryProvider = { text, implicit -> living.handle(text, implicit) }
        orchestrator.replyExpander = { said ->
            val rows = db.notificationEventDao().recent(200).map { com.unoone.agent.life.LifeFacts.Signal(it.packageName, it.title, it.text, it.postedAt) }
            com.unoone.agent.life.ReplyLane.resolveAll(said, rows, System.currentTimeMillis())?.let { (to, r) -> com.unoone.agent.life.ReplyLane.command(to, r.text) } }
        orchestrator.taughtPhrases = com.unoone.agent.life.TaughtPhraseService(db.memoryDao(), meansSomething = { orchestrator.meansSomething(it) })
        orchestrator.onConfirmationRequired = { msg, cb -> println("JOURNEY|   CONFIRM asked: ${msg.take(90)}"); cb.invoke(true) }
    }
    @After fun tearDown() { fixture.close(); db.close() }

    private suspend fun ask(p: String): List<com.unoone.agent.core.model.TimelineStep> {
        val before = orchestrator.timelineSteps.value
        runCatching { withTimeoutOrNull(60_000) { orchestrator.processCommand(p, InputType.TEXT) } }
        val after = orchestrator.timelineSteps.value
        val fresh = if (after.size >= before.size && after.take(before.size) == before) after.drop(before.size) else after
        println("JOURNEY|> ${p.take(70)}")
        for (s in fresh.takeLast(5)) println("JOURNEY|   ${s.status} | ${s.label} | ${s.detail.take(150).replace("\n", " / ")}")
        return fresh.filterNot { it.detail.contains("voiceModule") }
    }
    private fun List<com.unoone.agent.core.model.TimelineStep>.text() = joinToString(" ¦ ") { "${it.label}: ${it.detail}" }
    private suspend fun noteTitles() = db.noteDao().recent(50).map { it.title }

    @Test fun `notes - create, search, list and delete behave like a notebook`() = runBlocking {
        ask("create a note titled groceries with content milk, bread and eggs")
        ask("note that the plumber comes on Friday")
        ask("create note call the bank about the home loan")
        assertEquals(setOf("groceries", "the plumber comes on Friday", "call the bank about the home loan"), noteTitles().toSet())
        assertEquals("milk, bread and eggs", db.noteDao().recent(50).single { it.title == "groceries" }.content)

        // Searching and listing used to SAVE the question as a new note.
        val found = ask("search my notes for plumber").text()
        assertTrue(found, found.contains("the plumber comes on Friday"))
        assertTrue(ask("search notes for hotpot recipe").text().contains("No notes match 'hotpot recipe'"))
        val listed = ask("show my notes").text()
        for (title in listOf("groceries", "the plumber comes on Friday", "call the bank about the home loan")) assertTrue(listed, listed.contains(title))
        ask("what notes do I have")
        assertEquals("reading notes must not create any", 3, noteTitles().size)

        ask("delete notes about plumber")
        assertEquals(setOf("groceries", "call the bank about the home loan"), noteTitles().toSet())
    }

    @Test fun `the phone knows the time and the date without a brain`() = runBlocking {
        assertTrue(ask("what time is it").text().contains(Regex("It's \\d{1,2}:\\d{2} [AP]M\\.")))
        assertTrue(ask("what's today's date").text().contains("Today is "))
    }

    @Test fun `without a brain the owner is told what is true and what still works`() = runBlocking {
        for (request in listOf("add a meeting with Priya on Thursday at 1pm", "asdfghjkl")) {
            val shown = ask(request).text()
            assertTrue("$request → $shown", shown.contains("Brain not loaded"))
            assertTrue(shown, shown.contains("Model status"))
            assertFalse("no developer wording: $shown", shown.contains("System Error") || shown.contains("admission"))
        }
        val question = ask("what is the capital of Assam").text()
        assertTrue(question, question.contains("not loaded right now"))
        assertFalse(question, question.contains("please try again"))
    }

    @Test fun `a request UnoOne never performs is explained as such, brain or no brain`() = runBlocking {
        for ((request, why) in mapOf("pay the electricity bill" to "never pays", "what is my otp" to "passwords",
            "install whatsapp" to "does not install", "open my bank app" to "never pays",
            "send a message to mom saying I am late" to "never sends")) {
            val shown = ask(request).text()
            assertTrue("$request → $shown", shown.contains("Security Block"))
            assertTrue("$request → $shown", shown.contains(why))
            assertFalse(shown, shown.contains("Action blocked for security."))
        }
    }

    @Test fun `a reminder that mentions money is offered for review, not blocked`() = runBlocking {
        for (request in listOf("remind me to repay Rahul on Friday", "remind me about the rent payment tomorrow")) {
            val shown = ask(request).text()
            assertFalse("$request → $shown", shown.contains("Security Block"))
            assertTrue("$request → $shown", shown.contains("Open your calendar with this event filled in"))
        }
        // …while an actual payment order dressed as a reminder-shaped sentence is still stopped
        assertTrue(ask("open phonepe and repay rahul 500").text().contains("Security Block"))
    }

    @Test fun `prompts are written for a person`() = runBlocking {
        val shown = ask("draft a whatsapp to Rahul saying I will be late").text()
        assertTrue(shown, shown.contains("Nothing is sent"))
        assertFalse(shown, shown.contains("send_whatsapp)"))
        val all = ask("delete all my notes").text()
        assertTrue(all, all.contains("SECURITY CHECK: Delete ALL notes?"))
    }

    @Test fun `the whole journey stays in one conversation`() = runBlocking {
        for (p in listOf("create note one", "search my notes for one", "what time is it", "open my bank app", "hello")) ask(p)
        val turns = db.conversationTurnDao().allOnce()
        assertEquals(setOf("journey"), turns.map { it.threadId }.toSet())
        assertEquals(5, turns.count { it.role == "user" })
    }

    @Test fun `the owner can ask for their day with no brain loaded - and it is drawn from the phone`() = runBlocking {
        ask("note: i will renew the insurance policy this week")
        db.localReminderDao().insert(com.unoone.agent.storage.entity.LocalReminderEntity(id = "r1", title = "call the plumber",
            dueAt = System.currentTimeMillis() - 60_000, zoneId = "UTC", anchorDate = "2026-11-16", localTime = "10:00",
            recurrence = "NONE", createdAt = 1, updatedAt = 1))
        val day = ask("what's my day").text()
        assertTrue(day, day.contains("Your day — "))
        assertTrue(day, day.contains("Reminder: call the plumber"))
        assertTrue(day, day.contains("renew the insurance policy this week"))
        // this fixture has no notification access and no calendar permission: both must read as UNKNOWN
        assertTrue(day, day.contains("UnoOne has no notification access"))
        assertTrue(day, day.contains("events are unknown"))
        assertTrue(day, day.contains("Nothing was sent or changed."))
        assertFalse(day, day.contains("Brain not loaded"))
        for (other in listOf("morning briefing", "organize my day", "what do I owe", "what did I promise", "who is waiting on me"))
            assertTrue(other, ask(other).text().contains("Based on: "))
        // the brief is in the conversation, so a follow-up has it as context
        assertTrue(db.conversationTurnDao().allOnce().any { it.role == "assistant" && it.content.contains("Your day — ") })
        // and asking never wrote anything except the conversation itself
        assertEquals(1, noteTitles().size)
    }

    @Test fun `the owner can tell it things, change them, and ask later - with no brain loaded`() = runBlocking {
        assertTrue(ask("remember that Rahul's flight lands Friday 6pm").text().contains("I'll remember: \"Rahul's flight lands Friday 6pm\""))
        assertTrue(ask("actually, Rahul's flight lands Saturday 8am").text().contains("Updated. Now: \"Rahul's flight lands Saturday 8am\". Before: \"Rahul's flight lands Friday 6pm\""))
        val answer = ask("when does rahul's flight land?").text()
        assertTrue(answer, answer.contains("You told me: \"Rahul's flight lands Saturday 8am\""))
        assertTrue(answer, answer.contains("Before that you said: \"Rahul's flight lands Friday 6pm\""))
        // memory does not steal sentences that belong to other lanes
        ask("remember to buy groceries")
        assertEquals(listOf("buy groceries"), noteTitles())
        assertTrue(ask("what time is it").text().contains(Regex("It's \\d{1,2}:\\d{2} [AP]M\\.")))
        assertTrue(ask("search my notes for groceries").text().contains("buy groceries"))
        // a secret is refused
        assertTrue(ask("remember that my wifi password is hunter2").text().contains("I won't keep that"))
        // an unrelated question still goes to the brain lane
        assertTrue(ask("what is the capital of Assam").text().contains("not loaded right now"))
    }

    @Test fun `odd input never crashes and never invents an action`() = runBlocking {
        assertTrue(ask("").text().contains("Empty Input"))
        assertTrue(ask("   ").text().contains("Empty Input"))
        ask("create note " + "x".repeat(5000))
        assertEquals(1, noteTitles().size)
        assertEquals(40, noteTitles().single().length)
    }

    @Test fun `offline only - one sentence turns it on, web lookups are then refused, one sentence turns it off`() = runBlocking {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        try {
            assertTrue(ask("go offline only").text().contains("Offline only is on. I will not go online for anything"))
            assertTrue(com.unoone.agent.privacy.OfflineOnly.isOn(context))
            assertTrue(ask("are you online?").text().contains("Offline only is on. I am not going online"))
            val refused = ask("search the web for monsoon news").text()
            println("JOURNEY|   offline-only web ask → $refused")
            assertTrue(refused, refused.contains("Offline only is on, so I did not look that up"))
            assertTrue(ask("allow web lookups").text().contains("Offline only is off."))
            assertFalse(com.unoone.agent.privacy.OfflineOnly.isOn(context))
        } finally { com.unoone.agent.privacy.OfflineOnly.set(context, false) }
    }

    @Test fun `teach it once in words - the phrase then runs the full command through the normal pipeline`() = runBlocking {
        val learned = ask("when I say shopping time, create a note buy milk and bread").text()
        assertTrue(learned, learned.contains("Learned. When you say \"shopping time\", I will do: create a note buy milk and bread"))
        assertTrue(noteTitles().isEmpty())
        ask("Shopping time!")
        assertEquals(listOf("buy milk and bread"), noteTitles())
        assertTrue(ask("what have I taught you").text().contains("• \"shopping time\" → create a note buy milk and bread"))
        // a phrase that already means something cannot be taught over; a secret is refused; a loop is refused
        assertTrue(ask("when I say what's my day, create a note hello there").text().contains("already means something to me"))
        assertTrue(ask("when I say bank time, type my password hunter2 in the form").text().contains("I won't keep that"))
        assertTrue(ask("when I say go go, say go go again").text().contains("would loop"))
        // the phrase inside a longer sentence does nothing special
        assertEquals(1, noteTitles().size); ask("is it shopping time yet or not"); assertEquals(1, noteTitles().size)
        assertTrue(ask("forget the phrase shopping time").text().contains("no longer does anything special"))
        ask("shopping time"); assertEquals(1, noteTitles().size)
    }

    @Test fun `a written-down promise can be dismissed in words and then stays out of the brief`() = runBlocking {
        ask("note: i will renew the insurance policy this week")
        assertTrue(ask("what did I promise").text().contains("renew the insurance policy"))
        assertTrue("before the assistant's first check it says so", ask("stop reminding me about the insurance policy").text().contains("has not done its first check"))
        db.assistantRuntimeDao().upsert(com.unoone.agent.storage.entity.AssistantRuntimeEntity(id = "runtime",
            waCursor = 0, prefsJson = com.unoone.agent.assistant.AssistantPrefs().encode(), digestStateJson = "", sweeps = 1))
        val r = ask("stop reminding me about the insurance policy").text()
        assertTrue(r, r.contains("Dismissed. I won't bring up") && r.contains("Your note itself is unchanged."))
        assertFalse(ask("what did I promise").text().contains("renew the insurance policy"))
        assertEquals("the note is untouched", 1, noteTitles().size)
        // a dismiss that matches no promise is not swallowed
        assertFalse(ask("stop reminding me about the moon landing").text().contains("Dismissed"))
    }

    @Test fun `reply lane and voice lock work end to end`() = runBlocking {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val t = System.currentTimeMillis() - 60_000
        db.notificationEventDao().insert(com.unoone.agent.storage.entity.NotificationEventEntity(packageName = "com.whatsapp", title = "Amma", text = "call me?", postedAt = t, receivedAt = t))
        val reply = ask("reply to Amma saying I will call at six").text()
        println("JOURNEY|   reply lane → $reply")
        assertTrue(reply, reply.contains("Prepare this WhatsApp message as a draft") || reply.contains("send_whatsapp") || reply.contains("WhatsApp"))
        // nobody by that name wrote: the sentence is left alone and nothing is drafted to a stranger
        val unknown = ask("reply to Zubin saying hello there").text()
        assertFalse(unknown.contains("Executing send_whatsapp")); assertTrue(unknown, unknown.contains("I couldn't tell who \"Zubin\" is"))
        try {
            assertTrue(ask("voice lock on").text().contains("Voice lock is on."))
            assertTrue(com.unoone.agent.privacy.VoiceLock.isOn(context))
            assertTrue("typed commands still act while locked", ask("create a note buy eggs").text().isNotEmpty()); assertTrue(noteTitles().contains("buy eggs"))
            assertTrue(ask("voice lock off").text().contains("Voice lock is off."))
            assertFalse(com.unoone.agent.privacy.VoiceLock.isOn(context))
        } finally { com.unoone.agent.privacy.VoiceLock.set(context, false) }
    }
}
