package com.unoone.agent

import androidx.room.Room
import com.unoone.agent.storage.db.UnoOneDatabase
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import com.unoone.agent.core.task.*
import com.unoone.agent.core.runtime.GlobalTaskCancellation
import com.unoone.agent.storage.entity.NoteEntity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Pins the scheduled/background command entry: the receipt carries the coordinator's REAL
 * verdict (a TaskOutcome name, the same one an interactive command gets) — never an invented
 * success.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AgentScheduledReceiptTest {

    private lateinit var fixture: com.unoone.agent.task.NativeTaskFixture
    private lateinit var db: UnoOneDatabase
    private lateinit var orchestrator: AgentOrchestrator

    @Before
    fun setUp() {
        fixture = com.unoone.agent.task.NativeTaskFixture()
        com.unoone.agent.core.runtime.AgentRuntimeGate.setEnabled(true)
        db = Room.inMemoryDatabaseBuilder(fixture.context, UnoOneDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        orchestrator = AgentOrchestrator(
            context = fixture.context,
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
    fun `Stop between scheduler check and native entry never mints fresh authority`() = runBlocking {
        val captured = com.unoone.agent.core.runtime.GlobalTaskCancellation.generation
        com.unoone.agent.core.runtime.GlobalTaskCancellation.cancelAll()
        val receipt = orchestrator.processCommandWithReceipt("create note stale-cycle-proof", captured)
        assertEquals("CANCELLED", receipt.status)
        assertTrue(db.conversationTurnDao().allOnce().none { it.content.contains("stale-cycle-proof") })
    }

    @Test
    fun `scheduled run receipt is the run's real verdict`() = runBlocking {
        val receipt = orchestrator.processCommandWithReceipt("create note receipt-proof", com.unoone.agent.core.runtime.GlobalTaskCancellation.generation)
        assertEquals("status must be a TaskOutcome name",
            true, receipt.status in TaskOutcome.values().map { it.name })
        assertTrue("a receipt always says something concrete", receipt.summary.isNotBlank())
        assertTrue("the run recorded its turn",
            db.conversationTurnDao().allOnce().any { it.content.contains("receipt-proof") })
    }

    @Test
    fun `receipt without the runtime gate is honest NEEDS_USER, not failure`() = runBlocking {
        com.unoone.agent.core.runtime.AgentRuntimeGate.setEnabled(false)
        try {
            val receipt = orchestrator.processCommandWithReceipt("create note no-gate-proof", com.unoone.agent.core.runtime.GlobalTaskCancellation.generation)
            assertEquals("NEEDS_USER", receipt.status)
            assertTrue(receipt.summary.contains("disabled"))
        } finally {
            com.unoone.agent.core.runtime.AgentRuntimeGate.setEnabled(true)
        }
    }

    @Test
    fun `cancelled scheduled waiter revokes real runtime while native UI lease is occupied`() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var confirmations = 0
        orchestrator.onConfirmationRequired = { _, answer -> confirmations++; answer(true) }
        // Another real coordinator holds the PROCESS UI lease. No fake executor or TaskContext.
        val blocker = fixture.start(TaskScope()) { entered.complete(Unit); release.await() }
        entered.await()
        val waiter = launch(Dispatchers.Default) {
            orchestrator.processCommandWithReceipt("create note cancelled-worker-proof", GlobalTaskCancellation.generation)
        }
        try {
            val admitted = withTimeout(10_000) {
                orchestrator.taskRuntime.coordinator.tasks.first { rows -> rows.isNotEmpty() }.single()
            }
            waiter.cancel()
            // tasks is published inside submit, possibly BEFORE bind returns. Keep the resource
            // barrier closed until revocation is visible, covering that admission/ID-return race.
            withTimeout(10_000) {
                orchestrator.taskRuntime.coordinator.tasks.first { rows -> rows.any {
                    it.id == admitted.id && it.state in setOf(TaskState.CANCELLING, TaskState.CANCELLED)
                } }
            }
            release.complete(Unit)
            withTimeout(10_000) { waiter.join(); blocker.value.await() }
            assertEquals(TaskOutcome.CANCELLED, orchestrator.taskRuntime.await(admitted.id).outcome)
            assertEquals(0, confirmations)
            assertEquals(0, db.noteDao().recent(100).size)
            assertTrue(db.conversationTurnDao().allOnce().none { it.content.contains("cancelled-worker-proof") })
        } finally { waiter.cancel(); release.complete(Unit) }
    }

    @Test
    fun `scheduled provenance reaches actual sensitive tool policy without foreground approval`() = runBlocking {
        db.noteDao().insert(NoteEntity(title = "Keep", content = "Scheduled work cannot delete me", tags = "test"))
        com.unoone.agent.safety.SecurityLevel.set(fixture.context, com.unoone.agent.safety.SecurityLevel.OFF)
        var confirmations = 0
        orchestrator.onConfirmationRequired = { _, answer -> confirmations++; answer(true) }
        val receipt = withTimeout(10_000) {
            orchestrator.processCommandWithReceipt("delete all notes", GlobalTaskCancellation.generation)
        }
        assertEquals("NEEDS_USER", receipt.status)
        assertEquals(0, confirmations)
        assertEquals(1, db.noteDao().recent(100).size)
        assertTrue(orchestrator.timelineSteps.value.any { it.label == "Foreground review required" })
    }

}