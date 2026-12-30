package com.unoone.agent

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.unoone.agent.background.AgentTaskRunner
import com.unoone.agent.background.AgentTaskRuntime
import com.unoone.agent.background.ScheduledRunReceipt
import com.unoone.agent.storage.db.UnoOneDatabase
import com.unoone.agent.storage.entity.ScheduledTaskEntity
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import com.unoone.agent.core.runtime.AgentRuntimeGate
import com.unoone.agent.core.runtime.GlobalTaskCancellation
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
 * Pins the autonomous loop's core contract: user-authored instructions execute through the
 * injected executor (the real orchestrator in the app), every run's receipt is what the run
 * actually produced, a missing runtime is an honest NEEDS_USER receipt, and nothing runs twice
 * in one cycle — one-shot tasks end, interval tasks re-arm from the attempt time.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AgentTaskRunnerTest {

    private lateinit var db: UnoOneDatabase

    private var previousGate = true

    @Before
    fun setUp() {
        previousGate = AgentRuntimeGate.isEnabled()
        AgentRuntimeGate.setEnabled(true)
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            UnoOneDatabase::class.java,
        ).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() {
        AgentRuntimeGate.setEnabled(previousGate)
        db.close()
    }

    private fun task(id: String, nextRunAt: Long, interval: Long = 0) =
        ScheduledTaskEntity(id = id, title = "t-$id", instruction = "create note $id",
            nextRunAt = nextRunAt, intervalMillis = interval, createdAt = 100)

    // Review 18: a repeating task whose run was stopped from outside stayed marked "running", which
    // hid it from the scheduler (nothing planned at all) until someone opened the app.
    @Test
    fun `a repeating task whose run is cut short is closed and stays planned`() = runBlocking {
        val dao = db.agentTaskDao()
        com.unoone.agent.core.runtime.AgentRuntimeGate.setEnabled(true)
        dao.insert(task("daily", 1_000, interval = 60_000))
        try {
            AgentTaskRunner.runDue(dao, 1_000) { _, _ -> throw kotlinx.coroutines.CancellationException("job ended by the phone") }
            org.junit.Assert.fail("the cancellation must reach the worker")
        } catch (_: kotlinx.coroutines.CancellationException) { }
        val row = dao.get("daily")!!
        assertEquals("FAILED", row.lastRunStatus)
        assertTrue(row.lastReceipt!!.contains("cut short"))
        assertTrue(row.enabled)
        assertEquals("the next slot is planned", 61_000L, dao.nextEnabledTime())
        assertEquals(0, dao.inFlight())
    }

    @Test
    fun `a repeating task still marked running after a kill is planned, not forgotten`() = runBlocking {
        val dao = db.agentTaskDao()
        dao.insert(task("killed", 1_000, interval = 60_000))
        assertEquals(1, dao.markAttempt("killed", 1_000)) // the process died here
        assertEquals("the scheduler still sees its next time", 61_000L, dao.nextEnabledTime())
    }

    @Test
    fun `executor receives the original cycle generation not a new post Stop generation`() = runBlocking {
        val dao = db.agentTaskDao()
        com.unoone.agent.core.runtime.AgentRuntimeGate.setEnabled(true)
        dao.insert(task("captured", 10))
        val captured = com.unoone.agent.core.runtime.GlobalTaskCancellation.generation
        AgentTaskRunner.runDue(dao, 100) { _, generation ->
            // Barrier at exactly the former check -> executor admission gap.
            com.unoone.agent.core.runtime.GlobalTaskCancellation.cancelAll()
            assertEquals(captured, generation)
            assertTrue(generation != com.unoone.agent.core.runtime.GlobalTaskCancellation.generation)
            ScheduledRunReceipt("CANCELLED", "STOPPED", "Original cycle revoked")
        }
        assertEquals("CANCELLED", dao.get("captured")!!.lastRunStatus)
    }

    @Test
    fun `stop during first task prevents the rest of the captured cycle`() = runBlocking {
        val dao = db.agentTaskDao()
        com.unoone.agent.core.runtime.AgentRuntimeGate.setEnabled(true)
        dao.insert(task("first", 10)); dao.insert(task("second", 20))
        var calls = 0
        val ran = AgentTaskRunner.runDue(dao, 100) { _, _ ->
            calls++
            com.unoone.agent.core.runtime.GlobalTaskCancellation.cancelAll()
            ScheduledRunReceipt("CANCELLED", "NONE", "Stopped")
        }
        assertEquals(1, calls); assertEquals(1, ran)
        assertEquals(null, dao.get("second")!!.lastRunStatus)
    }

    @Test
    fun `crashed in flight one shot is excluded before grace and CAS has one winner`() = runBlocking {
        val dao = db.agentTaskDao(); dao.insert(task("claimed", 10))
        assertEquals(1, dao.markAttempt("claimed", 100))
        assertEquals(0, dao.markAttempt("claimed", 100))
        assertTrue(dao.dueTasks(101, 10).isEmpty())
        assertEquals(0, dao.enable("claimed", 101))
        assertEquals(0, dao.completeClaim("claimed", 99, "VERIFIED", "stale owner"))
        assertEquals("IN_FLIGHT", dao.get("claimed")!!.lastRunStatus)
    }

    @Test
    fun `concurrent claim barrier yields one owner only`() = runBlocking {
        val dao = db.agentTaskDao(); dao.insert(task("race", 10))
        val start = java.util.concurrent.CountDownLatch(1)
        val ready = java.util.concurrent.CountDownLatch(2)
        val workers = java.util.concurrent.Executors.newFixedThreadPool(2)
        try {
            val futures = (1..2).map { workers.submit<Int> {
                ready.countDown(); check(start.await(5, java.util.concurrent.TimeUnit.SECONDS))
                runBlocking { dao.markAttempt("race", 100) }
            } }
            assertTrue(ready.await(5, java.util.concurrent.TimeUnit.SECONDS)); start.countDown()
            assertEquals(1, futures.sumOf { it.get(5, java.util.concurrent.TimeUnit.SECONDS) })
        } finally { start.countDown(); workers.shutdownNow() }
    }

    @Test
    fun `due tasks run through the executor and receipts are exactly what the run produced`() = runBlocking {
        val dao = db.agentTaskDao()
        dao.insert(task("one", nextRunAt = 50))
        dao.insert(task("two", nextRunAt = 60))
        val executed = mutableListOf<String>()
        val ran = AgentTaskRunner.runDue(dao, now = 100, executor = { instruction, _ ->
            executed += instruction
            ScheduledRunReceipt("VERIFIED", "NONE", "Created note as asked.")
        })

        assertEquals(2, ran)
        assertEquals(listOf("create note one", "create note two"), executed)
        assertEquals("VERIFIED", dao.get("one")!!.lastRunStatus)
        assertEquals("NONE: Created note as asked.", dao.get("one")!!.lastReceipt)
        assertFalse("one-shot ends after its run", dao.get("one")!!.enabled)
        assertTrue(db.agentTaskDao().dueTasks(200, 10).isEmpty())
    }

    @Test
    fun `missing runtime yields an honest NEEDS_USER receipt and nothing is faked`() = runBlocking {
        val dao = db.agentTaskDao()
        dao.insert(task("g", nextRunAt = 50))
        AgentTaskRunner.runDue(dao, now = 100, executor = null)
        val done = dao.get("g")!!
        assertEquals("NEEDS_USER", done.lastRunStatus)
        assertTrue(done.lastReceipt!!.contains("No agent runtime"))
    }

    @Test
    fun `interval tasks are not consumed and a cycle never re-runs the same task`() = runBlocking {
        val dao = db.agentTaskDao()
        dao.insert(task("loop", nextRunAt = 50, interval = 60_000))
        var calls = 0
        val first = AgentTaskRunner.runDue(dao, now = 100, executor = { _, _ ->
            calls++
            ScheduledRunReceipt("RESPONDED", "NONE", "done")
        })
        assertEquals(1, first)
        assertEquals(1, calls)

        // Immediately after, the task is at its re-armed time (not due) — no double execution.
        assertTrue(AgentTaskRunner.runDue(dao, now = 150, executor = { _, _ ->
            calls++
            ScheduledRunReceipt("VERIFIED", "NONE", "should not happen")
        }) == 0)
        assertEquals(1, calls)
    }

    @Test
    fun `cancelling the actual job closes only the owned one shot without replay`() = runBlocking {
        val dao = db.agentTaskDao()
        dao.insert(task("once", 10))
        dao.insert(task("later", 20))
        val entered = CompletableDeferred<Unit>()
        val job = launch {
            AgentTaskRunner.runDue(dao, 100) { instruction, _ ->
                assertEquals("create note once", instruction)
                entered.complete(Unit)
                awaitCancellation()
            }
        }
        withTimeout(10_000) { entered.await() }
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
        val row = dao.get("once")!!
        assertFalse(row.enabled)
        assertEquals("INTERRUPTED", row.lastRunStatus)
        assertTrue(row.lastReceipt!!.contains("unknown"))
        assertEquals(0, dao.inFlight())
        assertEquals(null, dao.get("later")!!.lastRunStatus)
        assertEquals(listOf("later"), dao.dueTasks(Long.MAX_VALUE, 10).map { it.id })
    }

    @Test
    fun `Stop during worker setup cannot acquire a fresh generation at dispatch`() = runBlocking {
        val dao = db.agentTaskDao()
        dao.insert(task("waiting", 10))
        val generation = GlobalTaskCancellation.generation
        GlobalTaskCancellation.cancelAll()
        assertEquals(0, AgentTaskRunner.runPrepared(dao, 100, generation) { _, _ ->
            throw AssertionError("revoked cycle dispatched")
        })
        assertEquals(null, dao.get("waiting")!!.lastRunAt)
    }

    @Test
    fun `file backed restart fences uncertain claims and preserves only future repeat slot`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val name = "recovery-${java.util.UUID.randomUUID()}.db"
        fun open() = Room.databaseBuilder(context, UnoOneDatabase::class.java, name)
            .allowMainThreadQueries().build()
        val at = 1_000L
        val interval = 86_400_000L
        val expired = at + AgentTaskRunner.INTERRUPTED_GRACE_MS + 1
        try {
            db.close()
            db = open()
            val initial = db.agentTaskDao()
            initial.insert(task("once", at))
            initial.insert(task("daily", at, interval))
            assertEquals(1, initial.markAttempt("once", at))
            assertEquals(1, initial.markAttempt("daily", at))
            db.close()
            db = open()
            val restarted = db.agentTaskDao()
            AgentTaskRunner.recover(restarted, at + 1)
            assertEquals(2, restarted.inFlight())
            assertTrue(restarted.dueTasks(at + 1, 10).isEmpty())
            assertEquals(at + interval, restarted.nextEnabledTime())
            // A second death between sweep and finalization must be recoverable too.
            assertEquals(2, restarted.sweepInterrupted(expired - AgentTaskRunner.INTERRUPTED_GRACE_MS))
            db.close()
            db = open()
            val recovered = db.agentTaskDao()
            assertEquals(0, AgentTaskRunner.runDue(recovered, expired) { _, _ ->
                throw AssertionError("replayed an uncertain slot")
            })
            assertFalse(recovered.get("once")!!.enabled)
            assertEquals("INTERRUPTED", recovered.get("once")!!.lastRunStatus)
            assertEquals(0, recovered.completeClaim("once", at, "VERIFIED", "late"))
            assertEquals("FAILED", recovered.get("daily")!!.lastRunStatus)
            assertEquals(at + interval, recovered.nextEnabledTime())
            assertEquals(1, AgentTaskRunner.runDue(recovered, at + interval) { text, _ ->
                assertEquals("create note daily", text)
                ScheduledRunReceipt("RESPONDED", "NONE", "done")
            })
            assertEquals(at + 2 * interval, recovered.nextEnabledTime())
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }
}
