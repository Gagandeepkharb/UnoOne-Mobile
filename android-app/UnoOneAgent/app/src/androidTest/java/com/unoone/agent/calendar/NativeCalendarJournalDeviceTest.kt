package com.unoone.agent.calendar

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.unoone.agent.storage.db.UnoOneDatabase
import com.unoone.agent.storage.entity.CalendarOperationEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** Android SQLite/Room durability contract only. ParentSourcePhoneTest/live OEM CalendarProvider,
 * permission dialog + Compose end-to-end and encrypted physical-device qualification are pending. */
@RunWith(AndroidJUnit4::class)
class NativeCalendarJournalDeviceTest {
    @Test fun reservedOperationAndKnownUriSurviveReopenButAreNeverApproval()=runBlocking {
        val context=ApplicationProvider.getApplicationContext<Context>()
        val name="calendar-journal-${UUID.randomUUID()}.db"
        fun openDatabase()=Room.databaseBuilder(context,UnoOneDatabase::class.java,name).build()
        val operation=CalendarOperationEntity("operation","workflow","thread","digest","UNCERTAIN",null,"{}",1)
        try {
            openDatabase().let { db ->
                try {
                    db.conversationTurnDao().ensureThread("thread","Calendar journal test",1)
                    db.conversationWorkflowDao().insert(com.unoone.agent.storage.entity.ConversationWorkflowEntity("workflow","thread","LOCAL_CALENDAR_WRITE",1,"RESERVED","","",1))
                    val journal=RoomCalendarJournal(db); journal.reserve(operation)
                    assertEquals(operation,journal.get("workflow","thread"))
                    assertTrue(runCatching { journal.reserve(operation.copy(operationId="different")) }.isFailure)
                    journal.uri("operation","content://com.android.calendar/events/123")
                    assertNull(journal.get("workflow","another-thread"))
                } finally { db.close() }
            }
            openDatabase().let { db ->
                try {
                    val journal=RoomCalendarJournal(db)
                    assertEquals(operation.copy(eventUri="content://com.android.calendar/events/123"),journal.get("workflow","thread"))
                    assertEquals("NEEDS_RECONCILIATION",db.conversationWorkflowDao().links("workflow").single().status)
                    val provider=NativeCalendarProvider(context.contentResolver,{ false })
                    val service=NativeCalendarService(provider,journal)
                    assertTrue(runCatching { service.commit(CalendarCaller("workflow","thread",1,1),"digest") {} }.isFailure)
                    assertEquals("UNCERTAIN",journal.get("workflow","thread")!!.state)
                    db.openHelper.readableDatabase.query("SELECT name FROM sqlite_master WHERE type='trigger' AND tbl_name='calendar_operations'").use { assertFalse(it.moveToFirst()) }
                } finally { db.close() }
            }
        } finally { context.deleteDatabase(name) }
    }
}
