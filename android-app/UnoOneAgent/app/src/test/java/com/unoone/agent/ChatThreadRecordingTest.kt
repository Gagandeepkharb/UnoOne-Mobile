package com.unoone.agent

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.unoone.agent.core.model.InputType
import com.unoone.agent.storage.db.UnoOneDatabase
import com.unoone.agent.storage.entity.ConversationTurnEntity
import com.unoone.agent.core.runtime.GlobalTaskCancellation
import com.unoone.agent.core.task.*
import com.unoone.agent.task.NativeCommandIngress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.*
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.test.resetMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Thread continuity (chat-first redesign): while the UI layer supplies an ongoing
 * thread id, every command turns under it — the turns share one threadId, the thread
 * row is opened on the first turn and titled by the first user command (no model call),
 * and recall returns the bounded, role-prefixed, oldest→newest history. Session
 * semantics stay untouched: one sessionId per command invocation.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ChatThreadRecordingTest {

    private lateinit var fixture: com.unoone.agent.task.NativeTaskFixture
    private lateinit var db: UnoOneDatabase
    private lateinit var orchestrator: AgentOrchestrator

    @Before
    fun setUp() {
        fixture = com.unoone.agent.task.NativeTaskFixture()
        val context = fixture.context
        com.unoone.agent.core.runtime.AgentRuntimeGate.setEnabled(true)
        db = Room.inMemoryDatabaseBuilder(context, UnoOneDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        orchestrator = AgentOrchestrator(
            context = context,
            noteDao = db.noteDao(),
            actionLogDao = db.actionLogDao(),
            memoryDao = db.memoryDao(),
            skillDao = db.skillDao(),
            conversationDao = db.conversationTurnDao(),
        )
        runBlocking { orchestrator.ensureTaskScopesReady() }
    }

    @After
    fun tearDown() { fixture.close(); db.close() }

    @Test
    fun `commands in the wired thread share one threadId and open a titled thread row`() = runBlocking {
        orchestrator.activeThreadIdProvider = { "chat-thread-main" }
        orchestrator.processCommand("create note thread-proof-1", InputType.TEXT)
        orchestrator.processCommand("create note thread-proof-2", InputType.TEXT)

        val dao = db.conversationTurnDao()
        val turns = dao.allOnce()
        assertEquals("both commands still mint their own session ids", 2, turns.map { it.sessionId }.toSet().size)
        assertTrue("every turn rides the wired thread", turns.all { it.threadId == "chat-thread-main" })

        val thread = dao.getThread("chat-thread-main")
        assertNotNull("the first turn of the thread must open the thread row", thread)
        assertEquals("title is the first user command, never rewritten", "create note thread-proof-1", thread!!.title)
        assertTrue("the drawer ordering keeps the latest activity", thread.lastActiveAt >= thread.createdAt)
    }

    @Test
    fun `an unwired run keeps the legacy one-run-per-command thread semantics`() = runBlocking {
        orchestrator.processCommand("create note legacy-proof", InputType.TEXT)

        val userTurn = db.conversationTurnDao().allOnce().first { it.role == "user" }
        assertEquals("threadless runs fall back to their session id", userTurn.sessionId, userTurn.threadId)
        assertNotNull("the fallback still opens its own one-run thread", db.conversationTurnDao().getThread(userTurn.sessionId))
    }

    @Test
    fun `recall returns bounded role-prefixed history oldest to newest`() = runBlocking {
        val dao = db.conversationTurnDao()
        dao.insert(ConversationTurnEntity(sessionId = "s1", threadId = "t1", role = "user",
            content = "first question", inputType = "text", createdAt = 10))
        dao.insert(ConversationTurnEntity(sessionId = "s2", threadId = "t1", role = "assistant",
            content = "first answer", inputType = "text", createdAt = 20))
        dao.insert(ConversationTurnEntity(sessionId = "s3", threadId = "t2", role = "user",
            content = "other thread", inputType = "text", createdAt = 30))
        // Long content is capped per turn so the model budget stays bounded.
        dao.insert(ConversationTurnEntity(sessionId = "s4", threadId = "t1", role = "user",
            content = "x".repeat(260), inputType = "text", createdAt = 40))

        val recall = orchestrator.conversationRecallTurns("t1", 12)
        // 2026-12-22 U1: per-turn cap raised 200 → 400; a 260-char turn is now kept whole.
        assertEquals(
            listOf("User: first question", "UnoOne: first answer", "User: " + "x".repeat(260)),
            recall,
        )
        // Other threads never leak into recall, and the bound is honoured.
        assertTrue(dao.recentTurns("t2", 1).single().content == "other thread")
        assertEquals(3, orchestrator.conversationRecallTurns("t1", 3).size)
    }

    @Test
    fun `recall keeps the newest turns whole within its char budget`() = runBlocking {
        val dao = db.conversationTurnDao()
        for (i in 1..25) dao.insert(ConversationTurnEntity(sessionId = "s$i", threadId = "tb",
            role = if (i % 2 == 1) "user" else "assistant",
            content = "turn-$i " + "y".repeat(200), inputType = "text", createdAt = i.toLong() * 10))
        val recall = orchestrator.conversationRecallTurns("tb", 40)
        assertTrue("bounded by the char budget, not the turn count", recall.size < 25)
        assertTrue("oldest kept turn is first", recall.first().startsWith("User: turn-") || recall.first().startsWith("UnoOne: turn-"))
        assertTrue("newest turn is last", recall.last().endsWith("turn-25 " + "y".repeat(200)))
    }

    @Test
    fun `session start adopts the most recent non-archived thread when no provider is wired`() = runBlocking {
        val dao = db.conversationTurnDao()
        dao.ensureThread("older-thread", "older note", 100)
        dao.ensureThread("resume-thread", "newest title", 200)
        dao.insert(ConversationTurnEntity(sessionId = "s1", threadId = "resume-thread",
            role = "user", content = "remember my favourite colour is blue", inputType = "text", createdAt = 300))

        // No activeThreadIdProvider: the run must resume the latest live thread (Power-style
        // session-start adoption), not throw the turn into a one-run session.
        orchestrator.processCommand("create note adoption-proof", InputType.TEXT)

        val userTurn = dao.allOnce().first { it.role == "user" && it.content.contains("adoption-proof") }
        assertEquals("the run resumes the latest live thread", "resume-thread", userTurn.threadId)
        val recall = orchestrator.conversationRecallTurns("resume-thread", 12)
        assertEquals("recall rehydrates the adopted thread's earlier turn first",
            "User: remember my favourite colour is blue", recall.first())
        assertTrue("the new turn joins the same thread's recall",
            recall.contains("User: create note adoption-proof"))
    }

    @Test
    fun `archived threads are never adopted so an emptied store keeps legacy semantics`() = runBlocking {
        val dao = db.conversationTurnDao()
        dao.ensureThread("gone-thread", "archived note", 100)
        dao.archiveThread("gone-thread")

        orchestrator.processCommand("create note fresh-proof", InputType.TEXT)

        val userTurn = dao.allOnce().first { it.role == "user" && it.content.contains("fresh-proof") }
        assertEquals("with no live thread the legacy fallback stays", userTurn.threadId, userTurn.sessionId)
    }

    /** Hold the real process UI lease so accepted commands cannot record or execute yet.
     *  2026-12-19: the browser-lane vehicle is gone (Secure Browser removed); these adoption
     *  semantics are now verified directly on the queued command pipeline itself. */
    private suspend fun queuedCommand(
        transcript: String,
        ingress: NativeCommandIngress,
        afterAdmission: suspend () -> Unit = {},
        synchronous: Boolean = false,
    ): ConversationTurnEntity {
        val release = CompletableDeferred<Unit>()
        val held = CompletableDeferred<Unit>()
        val blocker = fixture.start(TaskScope(setOf(TaskCapability.UI_READ))) {
            held.complete(Unit)
            release.await()
        }
        withTimeout(10_000) { held.await() }
        try {
            val callerJob = currentCoroutineContext()[Job]
            val admission = withContext(ingress) {
                if (synchronous) orchestrator.taskRuntime.submitCommand(transcript)
                else orchestrator.taskRuntime.submitPreparedCommand(transcript, callerJob = callerJob)
            }
            assertTrue("real coordinator must accept the queued command", admission is Admission.Accepted)
            val id = (admission as Admission.Accepted).taskId
            assertTrue(db.conversationTurnDao().getSession(id.value).isEmpty())
            afterAdmission()
            release.complete(Unit)
            withTimeout(15_000) { orchestrator.taskRuntime.await(id) }
            return db.conversationTurnDao().getSession(id.value).first { it.role == "user" }
        } finally {
            release.complete(Unit)
            withTimeout(10_000) { blocker.value.await(); fixture.coordinator.await(blocker.id) }
        }
    }

    @Test fun `stale captured Stop cannot be refreshed by a newer admission generation`() = runBlocking {
        val ingress = orchestrator.captureCommandIngress()
        GlobalTaskCancellation.cancelAll()
        val admission = withContext(ingress) {
            orchestrator.taskRuntime.submitPreparedCommand("create note stale-ingress", admissionGeneration = GlobalTaskCancellation.generation)
        }
        assertTrue(admission is Admission.Rejected)
        assertTrue(db.conversationTurnDao().allOnce().isEmpty())
    }

    @Test fun `only new unspoken replies can auto read in the visible thread`() = runBlocking {
        orchestrator.activeThreadIdProvider = { "visible" }
        orchestrator.quickAnswerProvider = { com.unoone.agent.life.QuickAnswers.Answer("First reply", "Short reply", "calendar", true) }
        val generation = GlobalTaskCancellation.generation
        val reply = async(start = CoroutineStart.UNDISPATCHED) { orchestrator.readAloudReplies.first() }
        orchestrator.processCommand("what is the date today", InputType.TEXT)
        val event = withTimeout(5_000) { reply.await() }
        assertEquals("First reply", event.forThread("visible", generation))
        assertEquals(null, event.forThread("elsewhere", generation))
        assertEquals(null, event.forThread("visible", generation + 1))
        assertTrue(orchestrator.readAloudReplies.replayCache.isEmpty())
        val spoken = async(start = CoroutineStart.UNDISPATCHED) { orchestrator.readAloudReplies.first() }
        orchestrator.processCommand("what is the date today", InputType.VOICE)
        assertTrue(spoken.isActive)
        spoken.cancelAndJoin()
    }

    @Test fun `closed is not always caused by stop`() {
        assertEquals("UnoOne cannot start this request right now. No action started. (CLOSED)",
            orchestrator.notStartedWhy(RejectionReason.CLOSED))
        assertTrue(orchestrator.notStartedWhy(RejectionReason.STALE_EPOCH).contains("stopped"))
    }

    @Test fun `visible feed keeps the newest pair after two hundred turns`() = runBlocking {
        val dao = db.conversationTurnDao()
        val shown = "active-thread"
        dao.ensureThread(shown, "Existing conversation", 1)
        repeat(200) {
            dao.insert(ConversationTurnEntity(sessionId = "old", threadId = shown, role = "user",
                content = "prior $it", inputType = "text", createdAt = 2))
        }
        orchestrator.activeThreadIdProvider = { shown }
        orchestrator.processCommand("what is the date today", InputType.TEXT)
        val rendered = dao.observeThreadTurns(shown).first()
        assertEquals(200, rendered.size)
        assertEquals(listOf("user", "assistant"), rendered.takeLast(2).map { it.role })
        assertEquals("what is the date today", rendered[198].content)
        assertTrue(rendered.last().content, rendered.last().content.startsWith("Today is "))
        assertTrue(rendered.all { it.threadId == shown })
        assertEquals(202, dao.allOnce().size)
    }

    @Test fun `typed preparation can cross stop but voice and scheduled captures cannot`() = runBlocking {
        val ingress = NativeCommandIngress.capture("shown")
        GlobalTaskCancellation.cancelAll()
        withContext(ingress) {
            orchestrator.processCommand("hello", InputType.TEXT, ingress.stopGeneration)
            assertTrue(orchestrator.taskRuntime.submitPreparedCommand("hello", InputType.VOICE,
                ingress.stopGeneration) is Admission.Rejected)
            assertTrue(orchestrator.taskRuntime.submitPreparedCommand("hello", InputType.TEXT,
                ingress.stopGeneration, background = true) is Admission.Rejected)
        }
        assertEquals(listOf("user", "assistant"),
            db.conversationTurnDao().observeThreadTurns("shown").first().map { it.role })
    }

    @Test fun `stop after typed admission revokes queued work`() = runBlocking {
        val held = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val blocker = fixture.start(TaskScope(setOf(TaskCapability.UI_READ))) {
            held.complete(Unit)
            release.await()
        }
        try {
            withTimeout(10000) { held.await() }
            val admitted = orchestrator.taskRuntime.submitPreparedCommand("hello") as Admission.Accepted
            GlobalTaskCancellation.cancelAll()
            release.complete(Unit)
            withTimeout(10000) { orchestrator.taskRuntime.await(admitted.taskId) }
            assertTrue(db.conversationTurnDao().allOnce().isEmpty())
        } finally {
            release.complete(Unit)
            blocker.value.await()
        }
    }

}