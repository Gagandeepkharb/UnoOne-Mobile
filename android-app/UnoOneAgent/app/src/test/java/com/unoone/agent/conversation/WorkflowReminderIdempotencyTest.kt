package com.unoone.agent.conversation

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.impl.WorkManagerImpl
import androidx.work.impl.TestWorkManagerImpl
import androidx.work.impl.close
import androidx.work.impl.utils.taskexecutor.WorkManagerTaskExecutor
import com.unoone.agent.core.runtime.AgentRuntimeGate
import com.unoone.agent.core.runtime.GlobalTaskCancellation
import com.unoone.agent.organizer.*
import com.unoone.agent.storage.db.UnoOneDatabase
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.*
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34], application=Application::class)
class WorkflowReminderIdempotencyTest {
    @Test fun case17AtomicLinkedReminderDeduplicatesAndRejectsStaleOrChangedReview() = runBlocking {
        val context=ApplicationProvider.getApplicationContext<Context>()
        ReminderRuntime.resetForTests()
        val configuration=Configuration.Builder().build()
        val work=TestWorkManagerImpl(context,configuration,WorkManagerTaskExecutor(configuration.taskExecutor))
        WorkManagerImpl.setDelegate(work)
        val db=Room.inMemoryDatabaseBuilder(context,UnoOneDatabase::class.java).allowMainThreadQueries().build()
        val previous=AgentRuntimeGate.isEnabled(); AgentRuntimeGate.setEnabled(true)
        try {
            val organizer=LocalOrganizer(context,db); ReminderRuntime.pause()
            val generation=GlobalTaskCancellation.generation
            val workflow=UUID.randomUUID().toString()
            db.conversationWorkflowDao().insert(com.unoone.agent.storage.entity.ConversationWorkflowEntity(workflow,"thread","LOCAL_REMINDER",0,"RESERVED","","",1))
            val schedule=ReminderSchedule(LocalDate.now(ZoneOffset.UTC).plusDays(2),LocalTime.NOON,ZoneOffset.UTC,ReminderRecurrence.NONE)
            val first=organizer.saveWorkflowStep(workflow,"follow_up","Check manually",schedule,generation) {}
            val second=organizer.saveWorkflowStep(workflow,"follow_up","Check manually",schedule,generation) {}
            assertEquals(first.reminderId,second.reminderId)
            assertEquals(1,db.localReminderDao().count())
            assertEquals(first.reminderId,db.conversationWorkflowDao().link(workflow,"follow_up")!!.receiptId)
            assertTrue(first.detail.contains("paused by you"))
            assertTrue(runCatching { organizer.saveWorkflowStep(workflow,"follow_up","Changed title",schedule,generation) {} }.isFailure)
            // Hold the actual production mutations queue, expire the exact review, then release.
            val queued=UUID.randomUUID().toString()
            db.conversationWorkflowDao().insert(com.unoone.agent.storage.entity.ConversationWorkflowEntity(queued,"thread","LOCAL_REMINDER",1,"RESERVED","","",1))
            var clock=1000L
            val r=ReminderNativeReview("Queued",schedule,generation,1,false,clock)
            val acquired=java.util.concurrent.CountDownLatch(1)
            ReminderRuntime.mutations.lock()
            val saving=kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).async {
                acquired.countDown()
                runCatching { organizer.saveWorkflowStep(queued,"follow_up",r.title,r.schedule,generation) {
                    ReminderWorkflowPolicy.requireCurrent(r,r,1,generation,emptyList(),clock)
                } }
            }
            assertTrue(acquired.await(5,java.util.concurrent.TimeUnit.SECONDS))
            clock=301000L; ReminderRuntime.mutations.unlock()
            assertTrue(saving.await().isFailure)
            assertNull(db.conversationWorkflowDao().link(queued,"follow_up"))
            assertEquals(1,db.localReminderDao().count())
            clock=1001L
            val control=organizer.saveWorkflowStep(queued,"follow_up",r.title,r.schedule,generation) {
                ReminderWorkflowPolicy.requireCurrent(r,r,1,generation,emptyList(),clock)
            }
            assertEquals(control.reminderId,db.conversationWorkflowDao().link(queued,"follow_up")!!.receiptId)
            // Also hold Room's actual transaction executor AFTER the pre-queue guard.
            val roomQueued=UUID.randomUUID().toString()
            db.conversationWorkflowDao().insert(com.unoone.agent.storage.entity.ConversationWorkflowEntity(roomQueued,"thread","LOCAL_REMINDER",1,"RESERVED","","",1))
            val held=kotlinx.coroutines.CompletableDeferred<Unit>(); val release=kotlinx.coroutines.CompletableDeferred<Unit>()
            val blocker=kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).async {
                db.withTransaction { held.complete(Unit); release.await() }
            }
            held.await(); clock=1001L
            val checked=java.util.concurrent.CountDownLatch(1)
            val waiting=kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).async {
                runCatching { organizer.saveWorkflowStep(roomQueued,"follow_up",r.title,r.schedule,generation) {
                    ReminderWorkflowPolicy.requireCurrent(r,r,1,generation,emptyList(),clock); checked.countDown()
                } }
            }
            assertTrue(checked.await(5,java.util.concurrent.TimeUnit.SECONDS))
            clock=301000L; release.complete(Unit); blocker.await()
            assertTrue(waiting.await().isFailure)
            assertNull(db.conversationWorkflowDao().link(roomQueued,"follow_up"))
            assertEquals(2,db.localReminderDao().count())
            GlobalTaskCancellation.cancelAll()
            assertTrue(runCatching { organizer.saveWorkflowStep(UUID.randomUUID().toString(),"follow_up","Stopped",schedule,generation) {} }.isFailure)
            assertEquals(2,db.localReminderDao().count())
        } finally {
            db.close(); ReminderRuntime.resetForTests(); WorkManagerImpl.setDelegate(null); work.close(); AgentRuntimeGate.setEnabled(previous)
        }
    }
}
