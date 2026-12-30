package com.unoone.agent.calendar

import android.content.ContentUris
import androidx.core.net.toUri
import android.provider.CalendarContract.Events as E
import androidx.room.withTransaction
import com.unoone.agent.storage.db.UnoOneDatabase
import com.unoone.agent.storage.entity.CalendarOperationEntity
import com.unoone.agent.storage.entity.WorkflowStepLinkEntity
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal interface CalendarJournal {
    suspend fun reserve(row: CalendarOperationEntity)
    suspend fun get(workflow: String, thread: String): CalendarOperationEntity?
    suspend fun uri(id: String, uri: String)
    suspend fun verified(row: CalendarOperationEntity, uri: String)
}
internal class RoomCalendarJournal(private val db: UnoOneDatabase): CalendarJournal {
    override suspend fun reserve(row: CalendarOperationEntity) = db.withTransaction {
        check(db.conversationWorkflowDao().owner(row.workflowId)==row.threadId) { "Missing/different workflow owner" }
        db.conversationTurnDao().ensureThread(row.threadId,"Reviewed local workflow",row.createdAt)
        db.calendarOperationDao().reserve(row)
        db.conversationWorkflowDao().insertLink(WorkflowStepLinkEntity(row.workflowId,"calendar_write","NATIVE_CALENDAR",row.operationId,"NEEDS_RECONCILIATION",row.reviewDigest,row.createdAt))
    }
    override suspend fun get(workflow: String, thread: String)=db.calendarOperationDao().forWorkflow(workflow,thread)
    override suspend fun uri(id: String, uri: String) { check(db.calendarOperationDao().rememberUri(id,uri)==1) }
    override suspend fun verified(row: CalendarOperationEntity, uri: String) = db.withTransaction {
        val existing=checkNotNull(db.calendarOperationDao().forWorkflow(row.workflowId,row.threadId))
        require(existing.operationId==row.operationId && existing.eventUri==uri)
        if(existing.state!="VERIFIED_SAVED_LOCALLY") check(db.calendarOperationDao().verified(row.operationId,uri)==1)
        check(db.conversationWorkflowDao().recordStatus(row.workflowId,"calendar_write",row.operationId,"VERIFIED_SAVED_LOCALLY",System.currentTimeMillis())==1)
    }
}

/** Native UI is sole review issuer. No model/tool/notification/source entrypoint. Reviews live
 * only in this foreground service. Durable rows cannot produce a write after restore. */
internal class NativeCalendarService(val provider: NativeCalendarProvider, private val journal: CalendarJournal,
    private val qualificationCheck: suspend (() -> Unit) -> Unit = { guard -> guard(); provider.requireAtomicWrites() },
    private val now: ()->Long = System::currentTimeMillis) {
    private data class Prepared(val review: CalendarReview, val originalGuard: ()->Unit, val identity: String)
    private val reviews=mutableMapOf<String,Prepared>()
    @Synchronized fun clear() { reviews.clear() }
    @Synchronized fun invalidate(workflow: String) { reviews.remove(workflow) }
    suspend fun prepare(caller: CalendarCaller, selected: NativeCalendar, fields: CalendarFields, original: NativeEvent?, guard: ()->Unit): CalendarReview {
        qualificationCheck(guard)
        guard(); val identity=provider.identity(); provider.requireAtomicWrites(); check(provider.canRead() && provider.canWrite()); provider.requireCalendar(selected,guard)
        if(original!=null) {
            require(provider.read(original.id,selected,guard)==original) { "Event changed; refresh/reselect" }
            provider.requireEditable(original,selected)
        }
        val review=NativeCalendarPolicy.review(caller,selected,fields,original,now()); guard(); require(provider.identity()==identity)
        synchronized(this) { reviews[caller.workflow]=Prepared(review,guard,identity) }
        return review
    }
    suspend fun commit(caller: CalendarCaller, digest: String, currentGuard: ()->Unit): NativeCalendarResult {
        val prepared=synchronized(this) { checkNotNull(reviews[caller.workflow]) { "No fresh native approval" } }
        val guard = { prepared.originalGuard(); currentGuard(); provider.requireAtomicWrites(); require(provider.identity()==prepared.identity); NativeCalendarPolicy.requireCurrent(prepared.review,caller,digest,now()) }
        qualificationCheck(guard)
        guard()
        val r=synchronized(this) {
            val review=checkNotNull(reviews[caller.workflow]).review
            NativeCalendarPolicy.requireCurrent(review,caller,digest,now())
            reviews.remove(caller.workflow); review
        }
        guard(); provider.requireCalendar(r.calendar,guard)
        check(provider.canRead() && provider.canWrite())
        if(r.original!=null) require(provider.read(r.original.id,r.calendar,guard)==r.original)
        val knownUri=r.original?.let { ContentUris.withAppendedId(E.CONTENT_URI,it.id).toString() }
        val row=CalendarOperationEntity(r.operation,caller.workflow,caller.thread,digest,"UNCERTAIN",knownUri,encode(r),now())
        // A unique workflow reservation in the encrypted Room store is committed BEFORE dispatch.
        // Failure before dispatch is still conservative; persisted evidence is never a retry queue.
        journal.reserve(row)
        qualificationCheck(guard) // reservation may suspend behind a newer probe
        var uri=knownUri
        return try {
            guard(); NativeCalendarPolicy.requireCurrent(r,caller,digest,now())
            val returned=if(r.original==null) provider.create(r.calendar,r.fields,guard) else provider.update(r.calendar,r.original,r.fields,guard)
            val savedUri=returned.toString()
            uri=savedUri
            // Do not lose a returned URI merely because Stop cancelled the coroutine. Process death
            // before this finishes remains UNCERTAIN with no ID: manual inspection, never duplicate.
            if(knownUri==null) withContext(NonCancellable) { journal.uri(r.operation,savedUri) }
            guard(); verify(row.copy(eventUri=uri),guard)
        } catch(e: kotlinx.coroutines.CancellationException) { throw e }
        catch(_:Exception) { NativeCalendarResult.Uncertain(r.operation,uri) }
    }
    suspend fun reconcile(workflow: String, thread: String, guard: ()->Unit): NativeCalendarResult {
        guard(); val row=checkNotNull(journal.get(workflow,thread))
        // Never accept an arbitrary/user/model URI for an insert whose returned ID was lost.
        if(row.eventUri==null) return NativeCalendarResult.Uncertain(row.operationId,null)
        return try { verify(row,guard) }
        catch(e: kotlinx.coroutines.CancellationException) { throw e }
        catch(_:Exception) { NativeCalendarResult.Uncertain(row.operationId,row.eventUri) }
    }
    private suspend fun verify(row: CalendarOperationEntity, guard: ()->Unit): NativeCalendarResult {
        val expected=JSONObject(row.expectedJson)
        val purpose=expected.optString("purpose","ORDINARY_CALENDAR_WRITE")
        require(expected.optInt("version",1)==1)
        val c=expected.getJSONObject("calendar")
        val calendar=NativeCalendar(c.getLong("id"),c.getString("name"),c.getString("account"),c.getString("type"),c.getInt("access"))
        provider.requireCalendar(calendar,guard)
        val uri=checkNotNull(row.eventUri)
        val read=provider.read(NativeCalendarProvider.eventId(uri.toUri()),calendar,guard)
        if(purpose==CalendarProbePolicy.PURPOSE) {
            val original=expected.getJSONObject("original")
            val exact=original.keys().asSequence().all { key -> read.snapshot.containsKey(key) && read.snapshot[key]==if(original.isNull(key)) null else original.getString(key) }
            guard()
            // Inspection NEVER changes uncertainty or issues/activates a qualification receipt.
            return NativeCalendarResult.ProbeInspection(row.operationId,uri,exact,
                row.state=="PROBE_QUALIFIED" && CalendarProbePolicy.receiptMatches(expected,provider.identity()))
        }
        require(purpose=="ORDINARY_CALENDAR_WRITE")
        val f=expected.getJSONObject("fields")
        require(read.fields==CalendarFields(f.getString("title"),f.getLong("start"),f.getLong("end"),f.getString("zone")))
        val preserved=expected.getJSONObject("preserved")
        preserved.keys().forEach { key -> require(read.snapshot.containsKey(key) && read.snapshot[key]==if(preserved.isNull(key)) null else preserved.getString(key)) }
        guard(); journal.verified(row,uri)
        return NativeCalendarResult.NativeRecordVerified(row.operationId,uri)
    }
    private fun encode(r: CalendarReview): String {
        val preserved=JSONObject()
        r.original?.snapshot?.filterKeys { it !in setOf(E.TITLE,E.DTSTART,E.DTEND,E.EVENT_TIMEZONE) }?.forEach { (k,v) -> preserved.put(k,v ?: JSONObject.NULL) }
        return JSONObject().put("version",1).put("purpose","ORDINARY_CALENDAR_WRITE").put("calendar",JSONObject().put("id",r.calendar.id).put("name",r.calendar.name).put("account",r.calendar.account).put("type",r.calendar.accountType).put("access",r.calendar.access))
            .put("fields",JSONObject().put("title",r.fields.title).put("start",r.fields.start).put("end",r.fields.end).put("zone",r.fields.zone))
            .put("preserved",preserved).toString()
    }
}
