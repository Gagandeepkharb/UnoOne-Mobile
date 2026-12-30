package com.unoone.agent.conversation

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.unoone.agent.storage.db.UnoOneDatabase
import com.unoone.agent.storage.entity.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],manifest=Config.NONE,application=android.app.Application::class)
class WorkflowRecoveryRepairTest {
    private fun row(id: String="w",thread: String="thread",rev: Long=1,at: Long=1)=ConversationWorkflowEntity(id,thread,"MAIL_REPLY",rev,"RESERVED","task","digest",at)
    private fun link(id: String="w")=WorkflowStepLinkEntity(id,"mail_send","PROVIDER","operation","NEEDS_RECONCILIATION","digest",1)
    private fun memory()=Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(),UnoOneDatabase::class.java).allowMainThreadQueries().build()
    @Test fun actualProviderReservationReopensWithOriginalOwnerEvenWithoutAsyncMetadataFlush()=runBlocking {
        val context=ApplicationProvider.getApplicationContext<Context>(); val name="correlation-${UUID.randomUUID()}"
        fun open()=Room.databaseBuilder(context,UnoOneDatabase::class.java,name).allowMainThreadQueries().build()
        var db=open()
        try {
            // No publishState metadata flush happened. Production reservation alone must suffice.
            WorkflowReservationStore.reserve(db,row(),link()) {}
            db.close(); db=open()
            assertEquals("thread",db.conversationWorkflowDao().owner("w"))
            assertEquals("operation",db.conversationWorkflowDao().links("w").single().receiptId)
            assertEquals("w",db.conversationWorkflowDao().unresolved("thread").single().id)
            assertNotNull(db.conversationTurnDao().getThread("thread"))
            assertTrue(runCatching { WorkflowReservationStore.reserve(db,row(),link()) {} }.isFailure)
        } finally { db.close(); context.deleteDatabase(name) }
    }
    @Test fun fkAndCancellationPreventOrphansAndNewerRevisionCannotBeRebased()=runBlocking {
        val db=memory()
        try {
            assertTrue(runCatching { db.conversationWorkflowDao().insertLink(link()) }.isFailure)
            var checks=0
            assertTrue(runCatching { WorkflowReservationStore.reserve(db,row(),link()) { check(++checks<3) } }.isFailure)
            assertNull(db.conversationWorkflowDao().owner("w")); assertTrue(db.conversationWorkflowDao().links("w").isEmpty())
            db.conversationWorkflowDao().insert(row(rev=2))
            assertTrue(runCatching { WorkflowReservationStore.reserve(db,row(),link()) {} }.isFailure)
            assertTrue(db.conversationWorkflowDao().links("w").isEmpty())
            assertTrue(runCatching { WorkflowReservationStore.reserve(db,row(thread="wrong",rev=3),link()) {} }.isFailure)
        } finally { db.close() }
    }
    @Test fun moreThanTwentyWorkflowsAndFiftyThreadsKeepOldUnresolvedOwnersDiscoverable()=runBlocking {
        val db=memory()
        try {
            WorkflowReservationStore.reserve(db,row("old","old-thread"),link("old")) {}
            repeat(60) { n ->
                val id="new-$n"; val thread="thread-$n"
                db.conversationTurnDao().ensureThread(thread,"title",100L+n)
                db.conversationWorkflowDao().insert(row(id,"old-thread",at=100L+n).copy(checkpoint="STOPPED"))
            }
            assertEquals(20,db.conversationWorkflowDao().forThread("old-thread").size)
            assertEquals("old",db.conversationWorkflowDao().unresolved("old-thread").single().id)
            db.conversationTurnDao().archiveThread("old-thread")
            assertTrue(db.conversationTurnDao().observeThreads().first().any { it.id=="old-thread" })
            assertEquals(0,db.conversationWorkflowDao().unknownWorkflows())
            db.conversationWorkflowDao().insert(row("unknown").copy(checkpoint="FUTURE_UNKNOWN"))
            assertEquals(1,db.conversationWorkflowDao().unknownWorkflows())
            repeat(1001) { db.conversationWorkflowDao().insert(row("uncertain-$it")) }
            assertTrue(db.conversationWorkflowDao().unresolvedCount()>1000)
            assertEquals(1001,db.conversationWorkflowDao().unresolved("thread").size)
        } finally { db.close() }
    }
}
