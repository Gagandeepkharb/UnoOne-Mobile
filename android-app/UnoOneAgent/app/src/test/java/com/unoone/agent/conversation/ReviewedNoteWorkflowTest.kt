package com.unoone.agent.conversation

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.unoone.agent.core.runtime.AgentRuntimeGate
import com.unoone.agent.core.runtime.GlobalTaskCancellation
import com.unoone.agent.storage.db.UnoOneDatabase
import com.unoone.agent.storage.entity.NoteEntity
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],manifest=Config.NONE)
class ReviewedNoteWorkflowTest {
    private fun review(id: String=UUID.randomUUID().toString()) = NoteWorkflowPolicy.review(id,"original-thread",4,
        NoteDraft("Trip checklist","- Passport\n- Tickets"),GlobalTaskCancellation.generation,System.currentTimeMillis())
    private fun db()=Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(),UnoOneDatabase::class.java).allowMainThreadQueries().build()

    private suspend fun own(database: UnoOneDatabase,r: NoteNativeReview) {
        database.conversationWorkflowDao().insert(com.unoone.agent.storage.entity.ConversationWorkflowEntity(r.workflowId,r.threadId,"LOCAL_NOTE",r.revision,"RESERVED","","",r.preparedMs))
    }
    @Test fun exactReviewBindsWorkflowThreadRevisionBodyGenerationAndExpiry() {
        val r=review()
        NoteWorkflowPolicy.requireCurrent(r,r.threadId,r.revision,r.draft,r.generation,r.preparedMs)
        listOf<() -> Unit>(
            { NoteWorkflowPolicy.requireCurrent(r,"switched-thread",4,r.draft,r.generation,r.preparedMs) },
            { NoteWorkflowPolicy.requireCurrent(r,r.threadId,5,r.draft,r.generation,r.preparedMs) },
            { NoteWorkflowPolicy.requireCurrent(r,r.threadId,4,r.draft.copy(body="tampered"),r.generation,r.preparedMs) },
            { NoteWorkflowPolicy.requireCurrent(r,r.threadId,4,r.draft,r.generation+1,r.preparedMs) },
            { NoteWorkflowPolicy.requireCurrent(r,r.threadId,4,r.draft,r.generation,r.preparedMs+300000) },
            { NoteWorkflowPolicy.requireCurrent(r.copy(workflowId=UUID.randomUUID().toString()),r.threadId,4,r.draft,r.generation,r.preparedMs) }
        ).forEach { check -> assertThrows(IllegalArgumentException::class.java) { check() } }
        assertEquals(WorkflowCheckpoint.CONTINUE_REQUIRED,ConversationPolicy.restored(WorkflowCheckpoint.EXACT_REVIEW))
        assertEquals(WorkflowCheckpoint.NEEDS_RECONCILIATION,ConversationPolicy.restored(WorkflowCheckpoint.RESERVED))
    }
    @Test fun noteAndLinkAreAtomicIdempotentAndNeverOverwriteManualNotes() = runBlocking {
        val enabled=AgentRuntimeGate.isEnabled(); AgentRuntimeGate.setEnabled(true)
        val database=db()
        try {
            val manual=database.noteDao().insert(NoteEntity(title="Manual",content="must survive"))
            val r=review(); own(database,r); val saved=ReviewedNoteStore.save(database,r) {}
            assertEquals(saved,ReviewedNoteStore.save(database,r) {})
            assertNotEquals(manual,saved)
            assertEquals("must survive",database.noteDao().getById(manual)?.content)
            assertEquals(r.draft.body,database.noteDao().getById(saved)?.content)
            assertEquals(2,database.noteDao().allOnce().size)
            val link=database.conversationWorkflowDao().link(r.workflowId,NoteWorkflowPolicy.STEP)!!
            assertEquals("NOTE",link.kind); assertEquals(saved.toString(),link.receiptId); assertEquals(r.digest,link.reviewDigest)
            val other=NoteWorkflowPolicy.review(r.workflowId,r.threadId,5,r.draft.copy(body="different"),r.generation,System.currentTimeMillis())
            assertTrue(runCatching { ReviewedNoteStore.save(database,other) {} }.isFailure)
            assertEquals(2,database.noteDao().allOnce().size)
        } finally { database.close(); AgentRuntimeGate.setEnabled(enabled) }
    }
    @Test fun revokedOriginalSessionCannotSaveThroughFreshCallerGuard() = runBlocking {
        val enabled=AgentRuntimeGate.isEnabled(); AgentRuntimeGate.setEnabled(true)
        val database=db()
        try {
            val r=review(); own(database,r)
            com.unoone.agent.vaultbridge.VaultConnection.revoke()
            assertTrue(runCatching { ReviewedNoteStore.save(database,r) {} }.isFailure)
            assertTrue(database.noteDao().allOnce().isEmpty())
            assertTrue(database.conversationWorkflowDao().links(r.workflowId).isEmpty())
        } finally { database.close(); AgentRuntimeGate.setEnabled(enabled) }
    }
    @Test fun stopInsideTransactionRollsBackBothNoteAndLink() = runBlocking {
        val enabled=AgentRuntimeGate.isEnabled(); AgentRuntimeGate.setEnabled(true)
        val database=db()
        try {
            val r=review(); var calls=0
            assertTrue(runCatching { ReviewedNoteStore.save(database,r) { if(++calls==3) GlobalTaskCancellation.cancelAll() } }.isFailure)
            assertTrue(database.noteDao().allOnce().isEmpty())
            assertNull(database.conversationWorkflowDao().link(r.workflowId,NoteWorkflowPolicy.STEP))
        } finally { database.close(); AgentRuntimeGate.setEnabled(enabled) }
    }
    @Test fun lostCallerInsideTransactionRollsBackNoSilentRetry() = runBlocking {
        val enabled=AgentRuntimeGate.isEnabled(); AgentRuntimeGate.setEnabled(true)
        val database=db()
        try {
            var calls=0; val r=review()
            assertTrue(runCatching { ReviewedNoteStore.save(database,r) { if(++calls==3) throw CancellationException("caller left") } }.isFailure)
            assertTrue(database.noteDao().allOnce().isEmpty()); assertNull(database.conversationWorkflowDao().link(r.workflowId,NoteWorkflowPolicy.STEP))
        } finally { database.close(); AgentRuntimeGate.setEnabled(enabled) }
    }
    @Test fun deathAfterCommitReopensOneLinkedNoteNotAContinuation() = runBlocking {
        val context=ApplicationProvider.getApplicationContext<Context>(); val name="note-death-${UUID.randomUUID()}"
        val enabled=AgentRuntimeGate.isEnabled(); AgentRuntimeGate.setEnabled(true)
        fun open()=Room.databaseBuilder(context,UnoOneDatabase::class.java,name).allowMainThreadQueries().build()
        val r=review(); var database=open()
        try {
            own(database,r)
            val id=ReviewedNoteStore.save(database,r) {}
            database.close(); database=open()
            val link=database.conversationWorkflowDao().link(r.workflowId,NoteWorkflowPolicy.STEP)!!
            assertEquals(id.toString(),link.receiptId); assertEquals(1,database.noteDao().allOnce().size)
            assertEquals(r.draft.body,database.noteDao().getById(id)?.content)
            assertEquals(WorkflowCheckpoint.NEEDS_RECONCILIATION,ConversationPolicy.restored(WorkflowCheckpoint.RESERVED))
            assertEquals(WorkflowCheckpoint.CONTINUE_REQUIRED,ConversationPolicy.restored(WorkflowCheckpoint.EXACT_REVIEW))
        } finally { database.close(); context.deleteDatabase(name); AgentRuntimeGate.setEnabled(enabled) }
    }
    @Test fun onlyExplicitNoteComposeRequestsRouteNoParserReentry() {
        assertEquals(WorkflowKind.LOCAL_NOTE,ConversationPolicy.routes("Compose a note about packing"))
        assertEquals(WorkflowKind.LOCAL_NOTE,ConversationPolicy.routes("Make a checklist for camping"))
        assertNull(ConversationPolicy.routes("How do I compose a note?"))
        assertNull(ConversationPolicy.routes("Do not compose a note"))
        assertNull(ConversationPolicy.routes("Create Note")) // manual 0.10 action preserved
        assertTrue(NoteWorkflowPolicy.prompt("make a checklist").contains("Do not claim it is saved"))
    }
}
