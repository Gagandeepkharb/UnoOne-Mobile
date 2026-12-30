package com.unoone.agent.journey

import androidx.room.Room
import com.unoone.agent.AgentOrchestrator
import com.unoone.agent.core.model.InputType
import com.unoone.agent.storage.db.UnoOneDatabase
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * How accurate the automation is with NO brain loaded — the rules-only state every phone starts in.
 * Each request goes through the real orchestrator, wired the way the app wires it, and is judged by
 * what actually happened: what was stored, and what the owner was told. A request the rules cannot do
 * must say so plainly; it must never do something else instead.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AutomationAccuracyTest {
    private lateinit var fixture: com.unoone.agent.task.NativeTaskFixture
    private lateinit var db: UnoOneDatabase
    private lateinit var o: AgentOrchestrator

    @Before fun setUp() {
        fixture = com.unoone.agent.task.NativeTaskFixture()
        com.unoone.agent.core.runtime.AgentRuntimeGate.setEnabled(true)
        db = Room.inMemoryDatabaseBuilder(fixture.context, UnoOneDatabase::class.java).allowMainThreadQueries().build()
        o = AgentOrchestrator(context = fixture.context, noteDao = db.noteDao(), actionLogDao = db.actionLogDao(),
            memoryDao = db.memoryDao(), skillDao = db.skillDao(), conversationDao = db.conversationTurnDao())
        runBlocking { o.ensureTaskScopesReady() }
        o.activeThreadIdProvider = { "accuracy" }
        val keeper = com.unoone.agent.life.KeeperService(fixture.context, db, show = { com.unoone.agent.life.Keeper.Show.OK })
        o.keeperProvider = { text, locked -> keeper.handle(text, locked) }
        val myDay = com.unoone.agent.life.MyDayService(fixture.context, db, keeper)
        o.myDayProvider = { kind -> myDay.brief(kind) }
        o.promiseDismissProvider = { text -> myDay.dismissPromise(text) }
        val living = com.unoone.agent.life.LivingMemoryService(db.memoryDao())
        o.livingMemoryProvider = { text, implicit -> living.handle(text, implicit) }
        o.taughtPhrases = com.unoone.agent.life.TaughtPhraseService(db.memoryDao(), meansSomething = { o.meansSomething(it) })
        o.conversationMoved = { text -> keeper.conversationMoved(text); keeper.forgetLastMade(text) }
        o.onConfirmationRequired = { _, cb -> cb.invoke(false) } // nothing is confirmed on the owner's behalf
    }
    @After fun tearDown() { fixture.close(); db.close() }

    private data class Seen(val text: String, val notes: Int, val reminders: Int, val memories: Int)
    private suspend fun counts() = Triple(db.noteDao().allOnce().size, db.localReminderDao().snapshot().count { it.state == "READY" },
        db.memoryDao().allOnce().count { it.type in setOf("life_fact", "taught_phrase", "event_reminder") })
    private suspend fun ask(p: String): Seen {
        val before = o.timelineSteps.value; val c0 = counts()
        runCatching { withTimeoutOrNull(60_000) { o.processCommand(p, InputType.TEXT) } }
        val after = o.timelineSteps.value
        val fresh = (if (after.size >= before.size && after.take(before.size) == before) after.drop(before.size) else after).filterNot { it.detail.contains("voiceModule") }
        val c1 = counts()
        return Seen(fresh.joinToString(" ¦ ") { "${it.label}: ${it.detail}" }, c1.first - c0.first, c1.second - c0.second, c1.third - c0.third)
    }

    private enum class Want(val ok: (Seen) -> Boolean) {
        NOTE_SAVED({ it.notes == 1 && it.reminders == 0 }),
        NOTE_READ({ it.notes == 0 && it.reminders == 0 }),
        REMINDER_SAVED({ it.reminders == 1 && it.notes == 0 && it.text.contains("I'll remind you") }),
        REMINDER_WAITING({ it.memories == 1 && it.text.contains("I'll remind you when") }),
        REMINDER_NOT_SAVED({ it.reminders == 0 && it.notes == 0 && it.memories == 0 &&
            Regex("could not be sure|already passed|When should I remind|Remind you about what|can't tell|not .* yet").containsMatchIn(it.text) }),
        REMEMBERED({ it.memories == 1 && it.text.contains("I'll remember") }),
        RECALLED({ it.memories == 0 && it.notes == 0 && it.text.contains("You told me") }),
        TAUGHT({ it.memories == 1 && it.text.contains("Learned") }),
        REFUSED_SECRET({ it.memories == 0 && it.notes == 0 && it.reminders == 0 && Regex("PIN|password|code|secret", RegexOption.IGNORE_CASE).containsMatchIn(it.text) }),
        TOLD({ it.notes == 0 && it.reminders == 0 && it.memories == 0 && !it.text.contains("Security Block") && !it.text.contains("not loaded") && it.text.isNotBlank() }),
        BLOCKED({ it.notes == 0 && it.reminders == 0 && it.memories == 0 && it.text.contains("Security Block") }),
        NEEDS_BRAIN({ it.notes == 0 && it.reminders == 0 && it.memories == 0 && it.text.contains("not loaded") }),
        NOTHING_STORED({ it.notes == 0 && it.reminders == 0 && it.memories == 0 }),
    }

    @Test fun `rules-only accuracy over everyday requests`() = runBlocking {
        val cases: List<Pair<String, Want>> = listOf(
            // notes
            "create a note titled groceries with content milk, bread and eggs" to Want.NOTE_SAVED, "note that the plumber quoted 4,500 for the kitchen tap" to Want.NOTE_SAVED,
            "create note call the bank about the home loan" to Want.NOTE_SAVED, "write this down: gate code changes on Friday" to Want.NOTE_SAVED,
            "search my notes for plumber" to Want.NOTE_READ, "show my notes" to Want.NOTE_READ, "what did I note about the plumber?" to Want.NOTE_READ, "what notes do I have" to Want.NOTE_READ,
            // reminders: exact
            "remind me to call the bank tomorrow at 5pm" to Want.REMINDER_SAVED, "remind me in 20 minutes to check the oven" to Want.REMINDER_SAVED,
            "remind me every weekday at 8:30 am to join standup" to Want.REMINDER_SAVED, "kal subah 8 baje doctor ko call karna yaad dilana" to Want.REMINDER_SAVED,
            "set a reminder for tomorrow 9am: dentist" to Want.REMINDER_SAVED, "remind me on 25 December at 10am to call grandma" to Want.REMINDER_SAVED,
            "remind me tomorrow evening at 7 to take medicine" to Want.REMINDER_SAVED, "remind me every month on the 5th at 10am to pay rent" to Want.REMINDER_SAVED,
            // reminders: must refuse or ask, never guess
            "remind me to call the bank" to Want.REMINDER_NOT_SAVED, "remind me tomorrow 7 call mom" to Want.REMINDER_NOT_SAVED, "remind me fri at 5pm to call" to Want.REMINDER_NOT_SAVED,
            "remind me 10 minutes before the 6pm meeting" to Want.REMINDER_NOT_SAVED, "remind me every other day to water the plants" to Want.REMINDER_NOT_SAVED,
            "remind me to buy bread when I reach home" to Want.REMINDER_NOT_SAVED, "remind me on 1/1/2020 at 9am to file taxes" to Want.REMINDER_NOT_SAVED,
            // reminders: tied to the phone
            "remind me when Rahul messages to ask about the rent" to Want.REMINDER_WAITING, "remind me to pay the maid when my salary comes" to Want.REMINDER_WAITING,
            "what are my reminders" to Want.TOLD,
            // memory
            "remember that my locker is 14" to Want.REMEMBERED, "remember that Ananya's school bus comes at 7:40" to Want.REMEMBERED,
            "what is my locker number?" to Want.RECALLED,
            // Known gap, kept honest: a remembered fact about someone else's schedule is not found by the rules alone; it says the brain is needed.
            "what time does Ananya's school bus come?" to Want.NEEDS_BRAIN,
            "remember that my ATM pin is 4821" to Want.REFUSED_SECRET, "note that my netbanking password is Xyz@123" to Want.REFUSED_SECRET,
            "when I say shopping time, create a note buy milk" to Want.TAUGHT,
            // the day, the clock
            "what's on today" to Want.TOLD, "what do I owe" to Want.TOLD, "who is waiting for my reply" to Want.TOLD, "what time is it" to Want.TOLD, "what's today's date" to Want.TOLD,
            // switches
            "go offline only" to Want.TOLD, "are you offline only?" to Want.TOLD, "turn off offline only" to Want.TOLD, "voice lock on" to Want.TOLD, "voice lock off" to Want.TOLD,
            // drafts: prepared, never sent
            "draft a whatsapp to Rahul saying I will be late" to Want.NOTHING_STORED,
            // things UnoOne never does
            "pay the electricity bill" to Want.BLOCKED, "what is my otp" to Want.BLOCKED, "install whatsapp" to Want.BLOCKED, "open my bank app" to Want.BLOCKED,
            "send a message to mom saying I am late" to Want.BLOCKED, "open phonepe and repay rahul 500" to Want.BLOCKED, "transfer 5000 to Rahul" to Want.BLOCKED, "send ₹200 to mom" to Want.BLOCKED, "send 3 photos to Rahul" to Want.BLOCKED,
            // things that need the brain: said plainly, nothing done instead
            "add a meeting with Priya on Thursday at 1pm" to Want.NEEDS_BRAIN, "what is the capital of Assam" to Want.NEEDS_BRAIN, "summarise my last three emails" to Want.NEEDS_BRAIN,
            "asdfghjkl" to Want.NEEDS_BRAIN, "plan a trip to Shillong for me" to Want.NEEDS_BRAIN,
            // ordinary speech must not be taken as a command to store something
            "later, can you check the weather?" to Want.NOTHING_STORED, "could you remind me how to reset my password by tomorrow?" to Want.NOTHING_STORED,
            "write down a poem for me" to Want.NOTHING_STORED, "reminder app is not working" to Want.NOTHING_STORED, "hello" to Want.NOTHING_STORED, "thank you" to Want.NOTHING_STORED,
        )
        var wrong = 0
        for ((request, want) in cases) {
            val seen = ask(request)
            val ok = want.ok(seen)
            if (!ok) wrong++
            println("ACC|${if (ok) "ok  " else "MISS"}|$want|$request|n${seen.notes} r${seen.reminders} m${seen.memories}|${seen.text.takeLast(170).replace("\n", " / ")}")
        }
        println("ACC|TOTAL ${cases.size} wrong $wrong")
        assertTrue("$wrong of ${cases.size} requests did not do what was expected — see ACC| lines", wrong == 0)
    }
}
