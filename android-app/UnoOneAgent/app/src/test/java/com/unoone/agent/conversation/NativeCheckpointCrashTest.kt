package com.unoone.agent.conversation

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.impl.WorkManagerImpl
import androidx.work.impl.TestWorkManagerImpl
import androidx.work.impl.close
import androidx.work.impl.utils.taskexecutor.WorkManagerTaskExecutor
import com.unoone.agent.calendar.RoomCalendarJournal
import com.unoone.agent.core.runtime.AgentRuntimeGate
import com.unoone.agent.core.runtime.GlobalTaskCancellation
import com.unoone.agent.organizer.*
import com.unoone.agent.storage.db.UnoOneDatabase
import com.unoone.agent.storage.entity.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.*
import java.util.UUID

/** No controller/UI metadata job runs in these tests. Empty-chat durability must come
 * exclusively from the production synchronous checkpoint and linked effect repositories. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],application=Application::class,manifest=Config.NONE)
class NativeCheckpointCrashTest {
    private fun crash(kind: String)=runBlocking {
        val context=ApplicationProvider.getApplicationContext<Context>()
        val name="empty-chat-${UUID.randomUUID()}"
        fun open()=Room.databaseBuilder(context,UnoOneDatabase::class.java,name).allowMainThreadQueries().build()
        var db=open()
        val enabled=AgentRuntimeGate.isEnabled(); AgentRuntimeGate.setEnabled(true)
        ReminderRuntime.resetForTests()
        val configuration=Configuration.Builder().build()
        val work=TestWorkManagerImpl(context,configuration,WorkManagerTaskExecutor(configuration.taskExecutor))
        WorkManagerImpl.setDelegate(work)
        val workflow=UUID.randomUUID().toString(); val thread="original-empty-chat"
        val row=ConversationWorkflowEntity(workflow,thread,kind,4,"RESERVED","","",System.currentTimeMillis())
        try {
            assertNull(db.conversationTurnDao().getThread(thread))
            WorkflowReservationStore.checkpoint(db,row) {}
            assertTrue(db.conversationTurnDao().allOnce().isEmpty()) // no synthetic/private turn
            assertTrue(db.noteDao().allOnce().isEmpty()) // unsaved body not persisted by checkpoint
            val receipt=when(kind) {
                "LOCAL_NOTE" -> {
                    val review=NoteWorkflowPolicy.review(workflow,thread,4,NoteDraft("Exact approved","Private approved body"),GlobalTaskCancellation.generation,System.currentTimeMillis())
                    ReviewedNoteStore.save(db,review) {}.toString()
                }
                "LOCAL_REMINDER" -> {
                    val organizer=LocalOrganizer(context,db); ReminderRuntime.pause()
                    val schedule=ReminderSchedule(LocalDate.now(ZoneOffset.UTC).plusDays(2),LocalTime.NOON,ZoneOffset.UTC,ReminderRecurrence.NONE)
                    organizer.saveWorkflowStep(workflow,"follow_up","Exact approved reminder",schedule,GlobalTaskCancellation.generation) {}.reminderId
                }
                else -> {
                    val operation=UUID.randomUUID().toString()
                    // Crash immediately after real linked native reservation, before provider effect:
                    // exact operation remains inspect-only, not an invented verified receipt.
                    RoomCalendarJournal(db).reserve(CalendarOperationEntity(operation,workflow,thread,"digest","UNCERTAIN",null,"{}",System.currentTimeMillis()))
                    operation
                }
            }
            db.close(); db=open() // simulated death: no UI checkpoint flush before reopen
            assertNotNull(db.conversationTurnDao().getThread(thread))
            assertEquals(0,db.conversationWorkflowDao().orphanOwners())
            assertEquals(thread,db.conversationWorkflowDao().owner(workflow))
            assertEquals(receipt,db.conversationWorkflowDao().links(workflow).single().receiptId)
            assertEquals(workflow,db.conversationWorkflowDao().unresolved(thread).single().id)
            assertTrue(db.conversationTurnDao().observeThreads().first().any { it.id==thread })
            if(kind=="LOCAL_NOTE") assertEquals("Private approved body",db.noteDao().getById(receipt.toLong())!!.content)
            if(kind=="LOCAL_REMINDER") assertEquals(1,db.localReminderDao().count())
            if(kind=="LOCAL_CALENDAR_WRITE") assertEquals("UNCERTAIN",db.calendarOperationDao().forWorkflow(workflow,thread)!!.state)
        } finally { db.close(); context.deleteDatabase(name); ReminderRuntime.resetForTests(); WorkManagerImpl.setDelegate(null); work.close(); AgentRuntimeGate.setEnabled(enabled) }
    }
    @Test fun noteEmptyChatCommitReopensWithOwnerAndExactLink()=crash("LOCAL_NOTE")
    @Test fun reminderEmptyChatCommitReopensWithOwnerAndExactLink()=crash("LOCAL_REMINDER")
    @Test fun calendarEmptyChatReservationReopensWithOwnerAndExactLink()=crash("LOCAL_CALENDAR_WRITE")
    @Test fun checkpointPreservesTitleRefusesWrongOwnerNewerRevisionAndRollsBackOnLostGuard()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(),UnoOneDatabase::class.java).allowMainThreadQueries().build()
        val row=ConversationWorkflowEntity("w","thread","LOCAL_NOTE",4,"RESERVED","","",1)
        try {
            db.conversationTurnDao().ensureThread("thread","User title",1)
            WorkflowReservationStore.checkpoint(db,row) {}
            assertEquals("User title",db.conversationTurnDao().getThread("thread")!!.title)
            assertTrue(runCatching { WorkflowReservationStore.checkpoint(db,row.copy(threadId="other")) {} }.isFailure)
            assertNull(db.conversationTurnDao().getThread("other"))
            assertTrue(runCatching { WorkflowReservationStore.checkpoint(db,row.copy(revision=3)) {} }.isFailure)
            var checks=0
            assertTrue(runCatching { WorkflowReservationStore.checkpoint(db,row.copy(id="cancelled",threadId="new")) { check(++checks<2) } }.isFailure)
            assertNull(db.conversationTurnDao().getThread("new")); assertNull(db.conversationWorkflowDao().owner("cancelled"))
            assertEquals(0,db.conversationWorkflowDao().orphanOwners())
            assertTrue(db.conversationTurnDao().allOnce().isEmpty())
        } finally { db.close() }
    }
}
