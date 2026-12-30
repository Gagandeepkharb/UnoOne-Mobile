package com.unoone.agent.storage.db

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.unoone.agent.storage.entity.ScheduledTaskEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Pins the scheduled-task store's honesty invariants: due selection never repeats a re-armed
 * task in one cycle, attempts are marked BEFORE execution, one-shot completion disables, an
 * interval task re-arms from its attempt time, and a killed IN_FLIGHT run becomes an honest
 * INTERRUPTED receipt — never silent, never re-run invisibly.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AgentTaskDaoTest {

    private lateinit var db: UnoOneDatabase

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            UnoOneDatabase::class.java,
        ).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() { db.close() }

    private fun task(id: String, nextRunAt: Long, interval: Long = 0, enabled: Boolean = true) =
        ScheduledTaskEntity(id = id, title = "t-$id", instruction = "create note $id",
            nextRunAt = nextRunAt, intervalMillis = interval, enabled = enabled, createdAt = 100)

    @Test
    fun `dueTasks returns only enabled tasks at or past their run time, oldest first`() = runBlocking {
        val dao = db.agentTaskDao()
        dao.insert(task("late", nextRunAt = 50))
        dao.insert(task("future", nextRunAt = 500))
        dao.insert(task("disabled", nextRunAt = 10, enabled = false))
        dao.insert(task("latest", nextRunAt = 100))

        val due = dao.dueTasks(now = 300, limit = 10)
        assertEquals(listOf("late", "latest"), due.map { it.id })
        // The next enabled time counts overdue rows too, and never the disabled row.
        assertEquals(50L, dao.nextEnabledTime())
        dao.disable("late")
        dao.disable("latest")
        assertEquals(500L, dao.nextEnabledTime())
    }

    @Test
    fun `markAttempt re-arms interval tasks and leaves one-shots due`() = runBlocking {
        val dao = db.agentTaskDao()
        dao.insert(task("loop", nextRunAt = 100, interval = 60_000))
        dao.insert(task("once", nextRunAt = 100))

        dao.markAttempt("loop", at = 200)
        assertEquals("a repeating task keeps its clock time: next run is counted from when it was due",
            60_100L, dao.get("loop")!!.nextRunAt)
        // A phone that was off for a long while: one run now, then back on the same clock time.
        dao.insert(task("late", nextRunAt = 100, interval = 60_000))
        dao.markAttempt("late", at = 200_000)
        assertEquals(240_100L, dao.get("late")!!.nextRunAt)

        dao.markAttempt("once", at = 200)
        // The one-shot keeps its original run time and stays enabled until completion.
        assertEquals(100L, dao.get("once")!!.nextRunAt)
        assertTrue(dao.get("once")!!.enabled)
    }

    @Test
    fun `markCompleted disables a one-shot and records the receipt`() = runBlocking {
        val dao = db.agentTaskDao()
        dao.insert(task("once", nextRunAt = 100))
        dao.markAttempt("once", at = 200)
        dao.markCompleted("once", status = "VERIFIED", receipt = "Task outcome: VERIFIED")

        val done = dao.get("once")
        assertNotNull(done)
        assertEquals("VERIFIED", done!!.lastRunStatus)
        assertEquals("Task outcome: VERIFIED", done.lastReceipt)
        assertFalse(done.enabled)
        assertTrue("a disabled one-shot never runs again", dao.dueTasks(now = 1_000, limit = 10).isEmpty())
    }

    @Test
    fun `interval task stays enabled after completion and keeps its re-armed time`() = runBlocking {
        val dao = db.agentTaskDao()
        dao.insert(task("loop", nextRunAt = 100, interval = 60_000))
        dao.markAttempt("loop", at = 200)
        dao.markCompleted("loop", status = "VERIFIED", receipt = "ok")
        val kept = dao.get("loop")!!
        assertTrue(kept.enabled)
        assertTrue(dao.dueTasks(now = 300, limit = 10).isEmpty())
        assertTrue(kept.lastRunStatus == "VERIFIED")
    }

    @Test
    fun `sweepInterrupted turns stale in-flight rows into honest INTERRUPTED receipts`() = runBlocking {
        val dao = db.agentTaskDao()
        dao.insert(task("stale", nextRunAt = 1_000))
        dao.markAttempt("stale", at = 1_000)
        // Fresh and stale attempts; only the stale one sweeps.
        dao.insert(task("fresh", nextRunAt = 999_000_000))
        dao.markAttempt("fresh", at = 999_000_000)
        // A killed INTERVAL task sweeps to INTERRUPTED but must stay armed (it re-arms itself).
        dao.insert(task("loopi", nextRunAt = 1_000, interval = 60_000))
        dao.markAttempt("loopi", at = 1_000)

        val swept = dao.sweepInterrupted(cutoff = 100_000)
        assertEquals(2, swept)
        val stale = dao.get("stale")!!
        assertEquals("INTERRUPTED", stale.lastRunStatus)
        assertTrue(stale.lastReceipt!!.contains("interrupted"))
        assertEquals("IN_FLIGHT", dao.get("fresh")!!.lastRunStatus)

        // A killed one-shot NEVER re-runs invisibly: the sweep leaves it needing the user.
        assertEquals("a fresh one-shot interrupted run requires explicit re-enable", 1,
            dao.disableInterruptedOneShots())
        assertFalse(dao.get("stale")!!.enabled)
        assertTrue("killed one-shot is not due again", dao.dueTasks(now = 1_000_000_000, limit = 10)
            .none { it.id == "stale" })
        // 2026-11-30: a repeating task whose run was cut short is not repeated for that slot and is
        // not switched off for good either (a standing order that silently dies is worse): it waits
        // for its next time, which was set when the attempt began, with a receipt that says so.
        assertEquals(1, dao.resumeInterruptedRepeating())
        val loop = dao.get("loopi")!!
        assertTrue(loop.enabled)
        assertEquals("FAILED", loop.lastRunStatus)
        assertTrue(loop.lastReceipt!!.contains("cut short"))
        assertEquals("its next slot, not an immediate re-run", 61_000L, loop.nextRunAt)
        assertTrue(dao.dueTasks(now = 2_000, limit = 10).none { it.id == "loopi" })
        assertEquals(1, dao.inFlight())
    }

    @Test
    fun `enable disable and delete behave`() = runBlocking {
        val dao = db.agentTaskDao()
        dao.insert(task("t", nextRunAt = 100))
        assertEquals(1, dao.disable("t"))
        assertFalse(dao.get("t")!!.enabled)
        assertEquals(1, dao.enable("t", nextRunAt = 500))
        assertEquals(500L, dao.nextEnabledTime())
        assertEquals(1, dao.delete("t"))
        assertEquals(null, dao.get("t"))
    }
}