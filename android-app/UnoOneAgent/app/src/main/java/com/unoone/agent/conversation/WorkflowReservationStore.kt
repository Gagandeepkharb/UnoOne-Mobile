package com.unoone.agent.conversation

import androidx.room.withTransaction
import com.unoone.agent.storage.db.UnoOneDatabase
import com.unoone.agent.storage.entity.ConversationWorkflowEntity
import com.unoone.agent.storage.entity.WorkflowStepLinkEntity

/** The actual conversation Room repository. Does not touch provider HTTP/WAL. The caller
 * holds its metadata mutex; this single transaction owns thread, checkpoint and receipt link. */
internal object WorkflowReservationStore {
    /** Inert metadata only: never persist private unsaved note/mail/calendar bodies. May
     * join the caller's Room transaction; all provider work remains outside Room. */
    suspend fun checkpoint(database: UnoOneDatabase, row: ConversationWorkflowEntity, checkActive: ()->Unit) {
        require(row.checkpoint=="RESERVED")
        database.withTransaction {
            checkActive()
            val dao=database.conversationWorkflowDao()
            database.conversationTurnDao().ensureThread(row.threadId,"Reviewed local workflow",row.updatedAt)
            dao.insert(row)
            check(dao.owner(row.id)==row.threadId) { "Workflow owner changed" }
            check(dao.checkpoint(row.id,row.revision,row.checkpoint,row.taskId,row.sourceDigest,row.updatedAt)==1) { "Newer workflow revision exists" }
            checkActive()
        }
    }
    suspend fun reserve(database: UnoOneDatabase, row: ConversationWorkflowEntity, link: WorkflowStepLinkEntity, checkActive: ()->Unit) {
        require(row.id==link.workflowId && row.checkpoint=="RESERVED" && link.status=="NEEDS_RECONCILIATION")
        database.withTransaction {
            checkActive()
            val dao=database.conversationWorkflowDao()
            database.conversationTurnDao().ensureThread(row.threadId,"Reviewed local workflow",row.updatedAt)
            dao.insert(row)
            check(dao.owner(row.id)==row.threadId) { "Workflow owner changed" }
            check(dao.checkpoint(row.id,row.revision,row.checkpoint,row.taskId,row.sourceDigest,row.updatedAt)==1) { "Newer workflow revision exists" }
            check(dao.link(row.id,link.stepId)==null) { "Workflow step already reserved; reconcile" }
            checkActive(); dao.insertLink(link); checkActive()
        }
    }
}
