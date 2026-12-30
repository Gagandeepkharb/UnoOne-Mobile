package com.unoone.agent.organizer

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkManager
import androidx.work.impl.WorkManagerImpl
import androidx.work.impl.TestWorkManagerImpl
import androidx.work.impl.close
import androidx.work.impl.utils.taskexecutor.WorkManagerTaskExecutor
import com.unoone.agent.core.runtime.AgentRuntimeGate
import com.unoone.agent.core.runtime.GlobalTaskCancellation
import com.unoone.agent.storage.db.UnoOneDatabase
import com.unoone.agent.storage.entity.LocalReminderEntity
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.Before
import org.junit.After
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Actual in-memory Room DB, production LocalOrganizer/ReminderRuntime, real SQLite transaction.
 * Room's query interceptor runs on a DIRECT executor, so the latch stops the actual delegated SQL
 * statement (not a fake DAO count or an intent). A separate thread invokes synchronous global Stop.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LocalOrganizerSaveGenerationTest {
    private lateinit var workManager: WorkManagerImpl
    @Before fun installIsolatedRuntime() {
        ReminderRuntime.resetForTests()
        val context = ApplicationProvider.getApplicationContext<Context>()
        // A real WorkManager for this sandbox, not a swallowed initialization exception or mock.
        val configuration = Configuration.Builder().build()
        workManager = TestWorkManagerImpl(context, configuration, WorkManagerTaskExecutor(configuration.taskExecutor))
        WorkManagerImpl.setDelegate(workManager)
        WorkManager.getInstance(context) // fail fixture setup explicitly if initialization failed
        ReminderRuntime.install(context)
    }
    @After fun releaseRuntime() {
        ReminderRuntime.resetForTests()
        WorkManagerImpl.setDelegate(null)
        if (::workManager.isInitialized) workManager.close()
    }

    private val schedule = ReminderSchedule(LocalDate.now(ZoneOffset.UTC).plusDays(2), LocalTime.NOON,
        ZoneOffset.UTC, ReminderRecurrence.NONE)

    private class SqlBarrier : RoomDatabase.QueryCallback {
        @Volatile var writePrefix: String? = null
        val beforeCommit = AtomicBoolean(false)
        val reached = CountDownLatch(1)
        val release = CountDownLatch(1)
        private val armed = AtomicBoolean(true)
        private val depth = ThreadLocal.withInitial { 0 }
        override fun onQuery(sqlQuery: String, bindArgs: List<Any?>) {
            val sql = sqlQuery.replace("`", "").uppercase()
            if (sql.startsWith("BEGIN ")) depth.set((depth.get() ?: 0) + 1)
            val write = writePrefix?.let { sql.startsWith(it) } == true
            val commit = beforeCommit.get() && sql == "END TRANSACTION" && depth.get() == 1
            if ((write || commit) && armed.compareAndSet(true, false)) {
                println("ACTUAL_ROOM_BARRIER: $sql")
                reached.countDown()
                check(release.await(10, TimeUnit.SECONDS)) { "Test did not release actual SQLite boundary" }
            }
            if (sql == "END TRANSACTION") depth.set(((depth.get() ?: 0) - 1).coerceAtLeast(0))
        }
        fun awaitReached() = assertTrue("Actual Room SQL boundary was not reached", reached.await(10, TimeUnit.SECONDS))
    }
    private class Fixture(val barrier: SqlBarrier = SqlBarrier()) : AutoCloseable {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, UnoOneDatabase::class.java)
            .setQueryCallback(barrier, Executor { it.run() }).build()
        val service = LocalOrganizer(context, database)
        init {
            ReminderRuntime.pause()
        }
        override fun close() { barrier.release.countDown(); database.close() }
    }
    private suspend fun stopHasEntered(old: Long) {
        withTimeout(5_000) { while (GlobalTaskCancellation.generation == old) delay(1) }
    }
    private fun original() = LocalReminderEntity("original", "Original title", schedule.first().toInstant().toEpochMilli(),
        "Z", schedule.date.toString(), schedule.time.toString(), "NONE", createdAt = 1, updatedAt = 1)

    @Test(timeout = 30_000) fun staleDialogGenerationNeverWritesActualRoom() = runBlocking {
        val previous = AgentRuntimeGate.isEnabled(); AgentRuntimeGate.setEnabled(true)
        try { Fixture().use { f ->
            val generation = GlobalTaskCancellation.generation
            GlobalTaskCancellation.cancelAll()
            val result = runCatching { f.service.save("Review only", schedule, expectedGeneration = generation) }
            assertTrue(result.exceptionOrNull() is IllegalStateException)
            assertEquals(0, f.database.localReminderDao().count())
        } } finally { AgentRuntimeGate.setEnabled(previous) }
    }

    @Test(timeout = 30_000) fun stopWhileActualInsertIsQueuedRollsBackAndWaitsForTransaction() = runBlocking {
        val previous = AgentRuntimeGate.isEnabled(); AgentRuntimeGate.setEnabled(true)
        try { Fixture().use { f ->
            f.database.localReminderDao().count() // create/open schema before arming
            f.barrier.writePrefix = "INSERT OR ABORT INTO LOCAL_REMINDERS"
            val generation = GlobalTaskCancellation.generation
            val save = async(Dispatchers.IO) { runCatching { f.service.save("Revoked save", schedule, expectedGeneration = generation) } }
            f.barrier.awaitReached()
            val stop = async(Dispatchers.Default) { GlobalTaskCancellation.cancelAll() }
            stopHasEntered(generation)
            assertFalse("Stop must not return ahead of a pending commit/rollback", stop.isCompleted)
            f.barrier.release.countDown()
            assertTrue(save.await().exceptionOrNull() is IllegalStateException)
            stop.await()
            assertEquals(0, f.database.localReminderDao().count())
            assertFalse(ReminderRuntime.optedIn(f.context))
        } } finally { AgentRuntimeGate.setEnabled(previous) }
    }

    @Test(timeout = 30_000) fun stopWhileActualEditIsQueuedPreservesOriginalRowAndRevision() = runBlocking {
        val previous = AgentRuntimeGate.isEnabled(); AgentRuntimeGate.setEnabled(true)
        try { Fixture().use { f ->
            val row = original(); f.database.localReminderDao().insert(row)
            f.barrier.writePrefix = "UPDATE LOCAL_REMINDERS SET TITLE"
            val generation = GlobalTaskCancellation.generation
            val edit = async(Dispatchers.IO) { runCatching { f.service.save("Revoked edit", schedule, row, generation) } }
            f.barrier.awaitReached()
            val stop = async(Dispatchers.Default) { GlobalTaskCancellation.cancelAll() }
            stopHasEntered(generation); f.barrier.release.countDown()
            assertTrue(edit.await().exceptionOrNull() is IllegalStateException); stop.await()
            assertEquals(row, f.database.localReminderDao().get(row.id))
        } } finally { AgentRuntimeGate.setEnabled(previous) }
    }

    @Test(timeout = 30_000) fun commitWinnerReturnsSavedNotFalseFailureWhenStopArrivesAtEndTransaction() = runBlocking {
        val previous = AgentRuntimeGate.isEnabled(); AgentRuntimeGate.setEnabled(true)
        try { Fixture().use { f ->
            f.database.localReminderDao().count()
            f.barrier.beforeCommit.set(true)
            val generation = GlobalTaskCancellation.generation
            val save = async(Dispatchers.IO) { runCatching { f.service.save("Committed winner", schedule, expectedGeneration = generation) } }
            f.barrier.awaitReached() // outer endTransaction: production final validation already won
            val stop = async(Dispatchers.Default) { GlobalTaskCancellation.cancelAll() }
            stopHasEntered(generation)
            assertFalse(stop.isCompleted)
            f.barrier.release.countDown()
            val receipt = save.await().getOrThrow(); stop.await()
            assertTrue(receipt.startsWith("Reminder saved locally"))
            assertEquals(1, f.database.localReminderDao().count())
            assertFalse(ReminderRuntime.optedIn(f.context))
        } } finally { AgentRuntimeGate.setEnabled(previous) }
    }

    @Test(timeout = 30_000) fun callerCancellationAtActualInsertRollsBack() = runBlocking {
        val previous = AgentRuntimeGate.isEnabled(); AgentRuntimeGate.setEnabled(true)
        try { Fixture().use { f ->
            f.database.localReminderDao().count()
            f.barrier.writePrefix = "INSERT OR ABORT INTO LOCAL_REMINDERS"
            val save = launch(Dispatchers.IO) { f.service.save("Cancelled owner", schedule) }
            f.barrier.awaitReached(); save.cancel(); f.barrier.release.countDown(); save.join()
            assertEquals(0, f.database.localReminderDao().count())
        } } finally { AgentRuntimeGate.setEnabled(previous) }
    }

    @Test(timeout = 30_000) fun localPauseInvalidatesEnableAlreadyWaitingForRealMutationMutex() = runBlocking {
        val previous = AgentRuntimeGate.isEnabled(); AgentRuntimeGate.setEnabled(true)
        try { Fixture().use { f ->
            val row = original().copy(state = "BLOCKED")
            f.database.localReminderDao().insert(row)
            val generation = GlobalTaskCancellation.generation
            val deliveryGeneration = ReminderRuntime.captureDeliveryGeneration()
            ReminderRuntime.mutations.lock()
            val enable = async(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
                runCatching { f.service.enableDelivery(generation, deliveryGeneration) }
            }
            try {
                assertFalse(enable.isCompleted)
                ReminderRuntime.pause()
                assertEquals(generation, GlobalTaskCancellation.generation) // LOCAL pause, not global Stop
            } finally { ReminderRuntime.mutations.unlock() }
            assertTrue(enable.await().exceptionOrNull()?.message.orEmpty().contains("paused"))
            assertFalse(ReminderRuntime.optedIn(f.context))
            assertEquals(row, f.database.localReminderDao().get(row.id))
        } } finally { AgentRuntimeGate.setEnabled(previous) }
    }
}
