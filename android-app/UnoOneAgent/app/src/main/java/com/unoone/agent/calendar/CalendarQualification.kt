package com.unoone.agent.calendar

import android.content.ContentUris
import android.provider.CalendarContract.Events as E
import androidx.room.withTransaction
import com.unoone.agent.storage.db.UnoOneDatabase
import com.unoone.agent.storage.entity.*
import org.json.JSONObject
import java.util.UUID

internal data class CalendarProbeReview(val base: CalendarReview, val providerIdentity: String,
    val marker: String, val failureToken: String) {
    val digest get()=NativeCalendarPolicy.digest(listOf("native-calendar-probe-v1",base.digest,providerIdentity,marker,failureToken))
}
internal object CalendarProbePolicy {
    const val PURPOSE="NATIVE_CALENDAR_BEHAVIORAL_PROBE"
    fun requireDisposable(event: NativeEvent, now: Long) {
        require(event.fields.title=="UnoOne calendar test") { "Manually create and select the disposable event titled exactly UnoOne calendar test" }
        require(event.fields.end<now && event.fields.start>=0) { "Test event must be entirely in the past" }
        require(event.snapshot[E.DESCRIPTION].isNullOrEmpty() && event.snapshot[E.EVENT_LOCATION].isNullOrEmpty())
        require(event.snapshot[E.HAS_ALARM]=="0") { "Remove all reminders on the disposable test event" }
        require(event.snapshot[E.ALL_DAY]=="0" && event.snapshot[E.RRULE].isNullOrBlank() && event.snapshot[E.RDATE].isNullOrBlank())
    }
    fun isFinalFailure(message: String?, review: CalendarProbeReview) =
        message=="Found value ${review.marker} when expected ${review.failureToken} for column ${E.TITLE}"
    private fun exactSnapshot(a: JSONObject, b: JSONObject): Boolean {
        val keys=a.keys().asSequence().toSet()
        return keys==NativeCalendarProvider.EVENT_COLUMNS.toSet() && keys==b.keys().asSequence().toSet() &&
            keys.all { key -> a.isNull(key)==b.isNull(key) && (a.isNull(key) || a.getString(key)==b.getString(key)) }
    }
    fun receiptMatches(j: JSONObject, identity: String): Boolean =
        j.getInt("version")==1 && j.getString("purpose")==PURPOSE && j.getString("phase")=="QUALIFIED" &&
            j.getString("identity")==identity && j.getString("positiveIdentity")==identity && j.getString("rollbackIdentity")==identity &&
            j.getString("positiveCounts")=="1,0,1,1,1,1" && j.getBoolean("finalFailureReached") &&
            j.getBoolean("positiveReadbackExact") && j.getBoolean("rollbackReadbackExact") &&
            exactSnapshot(j.getJSONObject("original"),j.getJSONObject("positiveReadback")) &&
            exactSnapshot(j.getJSONObject("original"),j.getJSONObject("rollbackReadback"))
    fun evidence(review: CalendarProbeReview, phase: String): JSONObject {
        val r=review.base; val original=checkNotNull(r.original)
        return JSONObject().put("version",1).put("purpose",PURPOSE).put("phase",phase)
            .put("identity",review.providerIdentity).put("marker",review.marker).put("failureToken",review.failureToken)
            .put("calendar",JSONObject().put("id",r.calendar.id).put("name",r.calendar.name).put("account",r.calendar.account).put("type",r.calendar.accountType).put("access",r.calendar.access))
            .put("original",JSONObject().apply { original.snapshot.forEach { (k,v) -> put(k,v ?: JSONObject.NULL) } })
            .put("target",original.id).put("prepared",r.prepared).put("expires",r.prepared+NativeCalendarPolicy.TTL)
            .put("thread",r.caller.thread).put("workflow",r.caller.workflow).put("revision",r.caller.revision)
            .put("generation",r.caller.generation).put("sessionEpoch",r.origin.epoch).put("vault",r.origin.vault ?: JSONObject.NULL)
        // Review/approval/guard objects are never serialized; this is inert recovery evidence.
    }
}

internal interface CalendarProbeJournal {
    suspend fun reserve(row: CalendarOperationEntity, review: CalendarProbeReview, guard: ()->Unit)
    suspend fun evidence(row: CalendarOperationEntity, json: String, qualified: Boolean, guard: ()->Unit)
    suspend fun trustedReceipt(identity: String): Boolean
}
internal class RoomCalendarProbeJournal(private val db: UnoOneDatabase): CalendarProbeJournal {
    override suspend fun reserve(row: CalendarOperationEntity, review: CalendarProbeReview, guard: ()->Unit) = db.withTransaction {
        guard()
        val r=review.base; val dao=db.conversationWorkflowDao()
        db.conversationTurnDao().ensureThread(row.threadId,"Calendar support check",row.createdAt)
        dao.insert(ConversationWorkflowEntity(row.workflowId,row.threadId,"LOCAL_CALENDAR_WRITE",r.caller.revision,"RESERVED","","",row.createdAt))
        check(dao.owner(row.workflowId)==row.threadId)
        check(dao.checkpoint(row.workflowId,r.caller.revision,"RESERVED","","",row.createdAt)==1)
        db.calendarOperationDao().reserve(row)
        dao.insertLink(WorkflowStepLinkEntity(row.workflowId,"calendar_write","NATIVE_CALENDAR_PROBE",row.operationId,"NEEDS_RECONCILIATION",row.reviewDigest,row.createdAt))
        guard()
    }
    override suspend fun evidence(row: CalendarOperationEntity, json: String, qualified: Boolean, guard: ()->Unit) = db.withTransaction {
        guard()
        check(db.calendarOperationDao().probeEvidence(row.operationId,json,if(qualified) "PROBE_QUALIFIED" else "UNCERTAIN")==1)
        if(qualified) {
            check(db.conversationWorkflowDao().recordStatus(row.workflowId,"calendar_write",row.operationId,"PROBE_QUALIFIED",System.currentTimeMillis())==1)
        }
        guard()
    }
    override suspend fun trustedReceipt(identity: String): Boolean {
        // Latest native attempt only, not a search for any past success. Bounded to one full
        // evidence row; a replacement provider or newer uncertain attempt invalidates old passes.
        // No model/import/memory API can issue this row or its native source-kind link.
        val row=db.calendarOperationDao().probeReceipts().singleOrNull() ?: return false
        return runCatching {
            val j=JSONObject(row.expectedJson)
            row.state=="PROBE_QUALIFIED" && CalendarProbePolicy.receiptMatches(j,identity) &&
                db.conversationWorkflowDao().links(row.workflowId).any { it.kind=="NATIVE_CALENDAR_PROBE" && it.receiptId==row.operationId && it.status=="PROBE_QUALIFIED" }
        }.getOrDefault(false)
    }
}

/** Process-wide invalidation across controller instances. A probe starts invalidation before
 * its first suspending reservation. Failed reservation remains blocked (no old-success fallback).
 * Durable latest-attempt evidence is still read at each ordinary prepare/commit. */
internal object CalendarQualificationEpoch {
    private var epoch=0L
    private var probing=false
    private var readable=true
    @Synchronized fun snapshot(): Long? = if(!probing && readable) epoch else null
    @Synchronized fun begin(): Long {
        check(!probing) { "Another native support check is in flight" }
        probing=true; readable=false
        return ++epoch
    }
    @Synchronized fun finish(attempt: Long, reserved: Boolean) {
        check(probing && epoch==attempt)
        probing=false; readable=reserved
    }
}

/** Foreground one-use reviews; no startup writes, replay, cleanup, or restored authority. */
internal class CalendarQualification(private val provider: NativeCalendarProvider, private val journal: CalendarProbeJournal,
    private val now: ()->Long = System::currentTimeMillis) {
    private data class Prepared(val review: CalendarProbeReview, val guard: ()->Unit)
    private val reviews=mutableMapOf<String,Prepared>()
    private val inFlight=mutableMapOf<String,CalendarProbeReview>()
    private data class Qualification(val identity: String, val epoch: Long)
    @Volatile private var acceptedReceipt: Qualification?=null
    private var loadSequence=0L
    fun qualified(): Boolean = runCatching {
        val accepted=acceptedReceipt
        accepted!=null && accepted.epoch==CalendarQualificationEpoch.snapshot() && accepted.identity==provider.identity()
    }.getOrDefault(false)
    suspend fun loadReceipt(guard: ()->Unit) {
        guard(); val id=provider.identity()
        val sequence=synchronized(this) { ++loadSequence }
        val epoch=CalendarQualificationEpoch.snapshot()
        val accepted=epoch!=null && journal.trustedReceipt(id)
        guard()
        synchronized(this) {
            // Never let suspended A overwrite a newer load/clear/probe B, even in another controller.
            if(sequence==loadSequence) acceptedReceipt=if(accepted && epoch==CalendarQualificationEpoch.snapshot() && provider.identity()==id)
                Qualification(id,checkNotNull(epoch)) else null
        }
    }
    suspend fun requireLatest(guard: ()->Unit) {
        loadReceipt(guard); guard(); check(qualified()) { "Latest native support evidence is not qualified" }
    }
    @Synchronized fun clear() { reviews.clear(); inFlight.clear(); ++loadSequence; acceptedReceipt=null }
    @Synchronized fun invalidate(workflow: String) { reviews.remove(workflow); inFlight.remove(workflow) }
    fun prepare(caller: CalendarCaller, calendar: NativeCalendar, original: NativeEvent, guard: ()->Unit): CalendarProbeReview {
        guard(); require(provider.canRead() && provider.canWrite())
        val identity=provider.identity()
        provider.requireCalendar(calendar,guard)
        require(provider.read(original.id,calendar,guard)==original)
        provider.requireEditable(original,calendar); CalendarProbePolicy.requireDisposable(original,now())
        val base=NativeCalendarPolicy.review(caller,calendar,original.fields,original,now())
        val review=CalendarProbeReview(base,identity,"UnoOne calendar test probe ${UUID.randomUUID()}","UnoOne fail ${UUID.randomUUID()}")
        guard(); require(provider.identity()==identity)
        synchronized(this) { check(caller.workflow !in inFlight); reviews[caller.workflow]=Prepared(review,guard) }
        return review
    }
    suspend fun run(caller: CalendarCaller, digest: String, currentGuard: ()->Unit): NativeCalendarResult {
        val p=synchronized(this) {
            check(caller.workflow !in inFlight)
            checkNotNull(reviews.remove(caller.workflow)) { "No unused native probe review" }.also { inFlight[caller.workflow]=it.review }
        }
        val r=p.review; val base=r.base; val original=checkNotNull(base.original)
        val guard={ synchronized(this) { check(inFlight[caller.workflow]===r) { "Probe cancelled/replaced" } }; p.guard(); currentGuard(); require(r.digest==digest); NativeCalendarPolicy.requireCurrent(base,caller,base.digest,now()); require(provider.identity()==r.providerIdentity) }
        try { guard() } catch(e: Exception) { synchronized(this) { inFlight.remove(caller.workflow) }; throw e }
        val uri=ContentUris.withAppendedId(E.CONTENT_URI,original.id).toString()
        val evidence=CalendarProbePolicy.evidence(r,"RESERVED_BEFORE_DISPATCH")
        val row=CalendarOperationEntity(base.operation,caller.workflow,caller.thread,digest,"UNCERTAIN",uri,evidence.toString(),now())
        val attempt=try { CalendarQualificationEpoch.begin() }
            catch(e: Exception) { synchronized(this) { inFlight.remove(caller.workflow) }; throw e }
        var reserved=false
        val result=try {
            guard(); acceptedReceipt=null
            journal.reserve(row,r,guard)
            reserved=true
            guard()
            val counts=provider.probeBatch(r,false,guard)
            provider.requireCalendar(base.calendar,guard)
            val positiveReadback=provider.read(original.id,base.calendar,guard)
            require(positiveReadback==original) { "Positive control did not restore exact public snapshot" }
            guard()
            evidence.put("positiveCounts",counts.joinToString(",")).put("positiveReadbackExact",true)
                .put("positiveReadback",JSONObject().apply { positiveReadback.snapshot.forEach { (k,v) -> put(k,v ?: JSONObject.NULL) } })
                .put("positiveIdentity",provider.identity()).put("phase","ROLLBACK_PENDING")
            journal.evidence(row,evidence.toString(),false,guard)
            guard(); provider.probeBatch(r,true,guard) // only exact sentinel mismatch is accepted
            evidence.put("finalFailureReached",true).put("phase","ROLLBACK_READBACK_PENDING")
            journal.evidence(row,evidence.toString(),false,guard)
            provider.requireCalendar(base.calendar,guard)
            val rollbackReadback=provider.read(original.id,base.calendar,guard)
            require(rollbackReadback==original) { "Rollback did not restore exact public snapshot" }
            guard()
            evidence.put("rollbackReadbackExact",true)
                .put("rollbackReadback",JSONObject().apply { rollbackReadback.snapshot.forEach { (k,v) -> put(k,v ?: JSONObject.NULL) } })
                .put("rollbackIdentity",provider.identity()).put("phase","QUALIFIED").put("observed",now())
            journal.evidence(row,evidence.toString(),true,guard)
            guard()
            NativeCalendarResult.ProbeVerified(base.operation,uri,r.providerIdentity)
        } catch(e: kotlinx.coroutines.CancellationException) { throw e }
        catch(_:Exception) { acceptedReceipt=null; NativeCalendarResult.Uncertain(base.operation,uri) }
        finally {
            CalendarQualificationEpoch.finish(attempt,reserved)
            synchronized(this) { if(inFlight[caller.workflow]===r) inFlight.remove(caller.workflow) }
        }
        // Read actual latest durable evidence, not this run's success alone. The original
        // in-flight guard is retired now; retain caller/session authority while publishing.
        if(result is NativeCalendarResult.ProbeVerified) loadReceipt { p.guard(); currentGuard() }
        return result
        // Any failure retains known URI and backup; never restore blindly or retry either batch.
    }
}
