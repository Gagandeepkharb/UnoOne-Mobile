package com.unoone.agent

import androidx.room.Room
import com.unoone.agent.core.model.InputType
import com.unoone.agent.core.runtime.GlobalTaskCancellation
import com.unoone.agent.core.voice.VoiceIngress
import com.unoone.agent.storage.db.UnoOneDatabase
import com.unoone.agent.storage.entity.ConversationThreadEntity
import com.unoone.agent.storage.entity.ConversationTurnEntity
import com.unoone.agent.ui.chat.ThreadContinuity
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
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

/**
 * Conversation continuity (owner 2026-11-16: "the tool must not move to another conversation
 * from the reference of what was asked"). Measured on the unmodified 0.11.0 tree with the real
 * voice entry point: a spoken command opened a NEW thread named after its own request id and
 * the run then adopted that one-line thread, abandoning the ongoing conversation.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ConversationContinuityTest {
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
    }
    @After fun tearDown() { fixture.close(); db.close() }

    private val dao get() = db.conversationTurnDao()
    private suspend fun seed(thread: String, at: Long, text: String = "we are planning the Kaziranga trip") {
        dao.ensureThread(thread, text.take(60), at)
        dao.insert(ConversationTurnEntity(sessionId = "seed-$thread", threadId = thread, role = "user",
            content = text, inputType = "text", createdAt = at))
    }
    private fun voice(id: String, text: String) =
        VoiceIngress(id, text, GlobalTaskCancellation.generation, android.os.SystemClock.elapsedRealtime(), null, null)
    /** The real voice entry point. Speech output is not initialised in this fixture, so the spoken
     *  reply may throw AFTER the turns are recorded; only the recorded turns are asserted. */
    private suspend fun say(id: String, text: String) { runCatching { orchestrator.unifiedVoice.accept(voice(id, text)) } }
    private suspend fun threadIds(): Set<String> = dao.allOnce().map { it.threadId }.toSet()

    @Test fun `a spoken command stays in the ongoing conversation - real voice entry point`() = runBlocking {
        seed("ongoing", 100)
        say("voice-request-1", "create note pack the binoculars")
        assertEquals("no new thread may be opened", setOf("ongoing"), threadIds())
        assertNull("the request id must not become a thread", dao.getThread("voice-request-1"))
        assertEquals("ongoing", dao.mostRecentNonArchivedThreadId())
        val mine = dao.allOnce().filter { it.role == "user" && it.content == "create note pack the binoculars" }
        assertEquals("the spoken question is stored once, not twice", 1, mine.size)
        // and the model's recall for the follow-up still starts with what was asked before
        assertEquals("User: we are planning the Kaziranga trip", orchestrator.conversationRecallTurns("ongoing", 12).first())
    }

    @Test fun `several spoken commands in a row share one conversation`() = runBlocking {
        seed("ongoing", 100)
        say("v1", "create note pack the binoculars"); say("v2", "create note book the jeep safari"); say("v3", "create note carry rain jackets")
        assertEquals(setOf("ongoing"), threadIds())
        val recall = orchestrator.conversationRecallTurns("ongoing", 12)
        for (line in listOf("User: create note pack the binoculars", "User: create note book the jeep safari", "User: create note carry rain jackets"))
            assertTrue(line, recall.contains(line))
    }

    @Test fun `voice follows the conversation on screen, not merely the newest one`() = runBlocking {
        seed("older-on-screen", 100, "notes about the school project"); seed("newest", 500, "something else")
        orchestrator.activeThreadIdProvider = { "older-on-screen" }
        say("v1", "create note add the bibliography")
        val turn = dao.allOnce().single { it.content == "create note add the bibliography" }
        assertEquals("older-on-screen", turn.threadId)
        assertEquals(setOf("older-on-screen", "newest"), threadIds())
    }

    @Test fun `the very first spoken command opens exactly one conversation`() = runBlocking {
        say("first-ever", "create note hello")
        assertEquals(1, threadIds().size)
        say("second", "create note again")
        assertEquals("the second command continues the first conversation", 1, threadIds().size)
    }

    @Test fun `typed and spoken commands interleave in one conversation`() = runBlocking {
        seed("ongoing", 100)
        say("v1", "create note pack the binoculars")
        orchestrator.processCommand("create note typed follow up", InputType.TEXT)
        say("v2", "create note spoken follow up")
        assertEquals(setOf("ongoing"), threadIds())
    }

    @Test fun `an archived conversation is never resumed by voice`() = runBlocking {
        seed("archived-one", 900); dao.archiveThread("archived-one"); seed("live", 100)
        say("v1", "create note for the live thread")
        assertEquals("live", dao.allOnce().single { it.content == "create note for the live thread" }.threadId)
    }

    @Test fun `resolveOngoingThreadId - screen thread, else latest live thread, else blank`() = runBlocking {
        assertEquals("", orchestrator.resolveOngoingThreadId())
        seed("a", 100); seed("b", 200)
        assertEquals("b", orchestrator.resolveOngoingThreadId())
        orchestrator.activeThreadIdProvider = { "a" }
        assertEquals("a", orchestrator.resolveOngoingThreadId())
        orchestrator.activeThreadIdProvider = { "  " }
        assertEquals("a blank screen thread falls back to the latest", "b", orchestrator.resolveOngoingThreadId())
    }

    // ---- echo rule: only the run-start copy of the SAME spoken turn is dropped ----

    private fun turn(role: String, content: String, input: String, session: String, at: Long) =
        ConversationTurnEntity(sessionId = session, threadId = "t", role = role, content = content, inputType = input, createdAt = at)

    @Test fun `voice echo rule drops only the immediate duplicate from another session`() {
        val intake = turn("user", "open whatsapp", "voice", "intake", 1_000)
        assertTrue(ConversationTurnPolicy.isVoiceEcho("user", "open whatsapp", "voice", "run", intake, 3_000))
        // a genuine repeat is kept in every one of these cases
        assertFalse("after a reply", ConversationTurnPolicy.isVoiceEcho("user", "open whatsapp", "voice", "run",
            turn("assistant", "Opened WhatsApp", "voice", "run0", 2_000), 3_000))
        assertFalse("different words", ConversationTurnPolicy.isVoiceEcho("user", "open gmail", "voice", "run", intake, 3_000))
        assertFalse("typed", ConversationTurnPolicy.isVoiceEcho("user", "open whatsapp", "text", "run", intake, 3_000))
        assertFalse("typed original", ConversationTurnPolicy.isVoiceEcho("user", "open whatsapp", "voice", "run",
            turn("user", "open whatsapp", "text", "intake", 1_000), 3_000))
        assertFalse("same session", ConversationTurnPolicy.isVoiceEcho("user", "open whatsapp", "voice", "intake", intake, 3_000))
        assertFalse("long after", ConversationTurnPolicy.isVoiceEcho("user", "open whatsapp", "voice", "run", intake,
            1_000 + ConversationTurnPolicy.VOICE_ECHO_WINDOW_MS + 1))
        assertFalse("assistant turns are never dropped", ConversationTurnPolicy.isVoiceEcho("assistant", "open whatsapp", "voice", "run", intake, 3_000))
        assertFalse("empty thread", ConversationTurnPolicy.isVoiceEcho("user", "open whatsapp", "voice", "run", null, 3_000))
    }

    @Test fun `repeating the same typed command is recorded both times`() = runBlocking {
        orchestrator.activeThreadIdProvider = { "t" }
        orchestrator.processCommand("create note same words", InputType.TEXT)
        orchestrator.processCommand("create note same words", InputType.TEXT)
        assertEquals(2, dao.allOnce().count { it.role == "user" && it.content == "create note same words" })
    }

    // ---- which conversation a screen with nothing selected uses ----

    @Test fun `a screen resumes the latest live thread and mints a new one only when there is none`() {
        fun t(id: String, last: Long, archived: Boolean = false) = ConversationThreadEntity(id = id, title = id, createdAt = 1, lastActiveAt = last, archived = archived)
        assertNull(ThreadContinuity.latest(emptyList()))
        assertEquals("fresh", ThreadContinuity.resumeOrNew(emptyList()) { "fresh" })
        val list = listOf(t("archived-newest", 900, archived = true), t("live-old", 100), t("live-new", 500))
        assertEquals("live-new", ThreadContinuity.latest(list))
        assertEquals("live-new", ThreadContinuity.resumeOrNew(list) { error("must not mint a new thread") })
        assertEquals("fresh", ThreadContinuity.resumeOrNew(listOf(t("only-archived", 9, archived = true))) { "fresh" })
    }
}
