package com.unoone.agent.calendar

import android.content.Context
import android.content.OperationApplicationException
import android.provider.CalendarContract
import android.provider.CalendarContract.Events as E
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.unoone.agent.storage.db.UnoOneDatabase
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode
import org.robolectric.shadows.ShadowContentResolver

/** Actual ContentResolver/ContentProviderOperation and Room paths, not fake success booleans.
 * Transactional and nontransactional fixtures exercise exactly the production probe batches. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],manifest=Config.NONE,application=android.app.Application::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class CalendarQualificationTest {
    private lateinit var fixture: CalendarSqliteProvider
    private lateinit var provider: NativeCalendarProvider
    private lateinit var database: UnoOneDatabase
    private lateinit var journal: RoomCalendarProbeJournal
    private lateinit var qualification: CalendarQualification
    private lateinit var calendar: NativeCalendar
    private lateinit var original: NativeEvent
    private var identity="fixture-package/component/version/signer/build-A"
    private var clock=System.currentTimeMillis()
    private val caller=CalendarCaller("probe-workflow","original-thread",7,12)
    @Before fun setup() {
        val context=ApplicationProvider.getApplicationContext<Context>()
        fixture=Robolectric.buildContentProvider(CalendarSqliteProvider::class.java).create().get()
        ShadowContentResolver.registerProviderInternal(CalendarContract.AUTHORITY,fixture)
        provider=NativeCalendarProvider(context.contentResolver,{true},{ qualification.qualified() },{identity})
        database=Room.inMemoryDatabaseBuilder(context,UnoOneDatabase::class.java).allowMainThreadQueries().build()
        journal=RoomCalendarProbeJournal(database)
        qualification=CalendarQualification(provider,journal) { clock }
        calendar=provider.calendars {}.single { it.id==42L }
        // Test fixture seed only. Production never creates its own disposable event.
        val fields=CalendarFields("UnoOne calendar test",946684800000,946688400000,"UTC")
        val id=fixture.db.insertOrThrow("events",null,NativeCalendarProvider.changes(fields).apply { put(E.CALENDAR_ID,42) })
        original=provider.read(id,calendar) {}
    }
    @After fun close() { database.close(); fixture.db.close() }
    private fun review(guard: ()->Unit = {})=qualification.prepare(caller,calendar,original,guard)
    private fun read()=provider.read(original.id,calendar) {}
    private suspend fun row()=checkNotNull(database.calendarOperationDao().forWorkflow(caller.workflow,caller.thread))

    @Test fun positiveAndRollbackExecuteAndActivateOnlyExactProviderReceipt()=runBlocking {
        assertFalse(qualification.qualified())
        assertTrue(runCatching { provider.create(calendar,original.fields) {} }.isFailure)
        val r=review()
        assertEquals(0,fixture.batches) // prepare is read only
        fixture.beforeBatch={ runBlocking {
            val saved=row()
            assertNotNull(saved.eventUri)
            assertEquals("UNCERTAIN",saved.state)
            assertEquals("NATIVE_CALENDAR_PROBE",database.conversationWorkflowDao().links(caller.workflow).single().kind)
            assertEquals(caller.thread,database.conversationWorkflowDao().owner(caller.workflow))
        } }
        assertTrue(qualification.run(caller,r.digest) {} is NativeCalendarResult.ProbeVerified)
        assertEquals(2,fixture.batches); assertEquals(original,read()); assertEquals("PROBE_QUALIFIED",row().state)
        assertTrue(qualification.qualified()); assertTrue(journal.trustedReceipt(identity))
        assertTrue(runCatching { qualification.run(caller,r.digest) {} }.isFailure)
        val restarted=CalendarQualification(provider,journal) { clock }
        assertFalse(restarted.qualified()); restarted.loadReceipt {}; assertTrue(restarted.qualified())
        identity="fixture-package/component/version/signer/build-B"
        assertFalse(qualification.qualified()); restarted.loadReceipt {}; assertFalse(restarted.qualified())
    }
    @Test fun nontransactionalProviderLeavesMarkerAndNeverQualifiesOrCleansUp()=runBlocking {
        fixture.transactional=false
        val r=review()
        assertTrue(qualification.run(caller,r.digest) {} is NativeCalendarResult.Uncertain)
        assertEquals(r.marker,read().fields.title); assertEquals(2,fixture.batches)
        assertEquals("UNCERTAIN",row().state); assertFalse(journal.trustedReceipt(identity)); assertFalse(qualification.qualified())
        val result=NativeCalendarService(provider,RoomCalendarJournal(database)).reconcile(caller.workflow,caller.thread) {}
        assertTrue(result is NativeCalendarResult.ProbeInspection)
        assertFalse((result as NativeCalendarResult.ProbeInspection).exactOriginal)
        assertFalse(result.qualifiedReceipt); assertEquals(2,fixture.batches)
    }
    @Test fun earlyRollbackFailureWithUnchangedRecordIsNotRollbackEvidence()=runBlocking {
        val r=review()
        fixture.beforeBatch={ if(fixture.batches==2) throw OperationApplicationException("Expected 1 row but actual 0") }
        assertTrue(qualification.run(caller,r.digest) {} is NativeCalendarResult.Uncertain)
        assertEquals(original,read()); assertFalse(qualification.qualified())
        val j=org.json.JSONObject(row().expectedJson)
        assertFalse(j.optBoolean("finalFailureReached"))
        val result=NativeCalendarService(provider,RoomCalendarJournal(database)).reconcile(caller.workflow,caller.thread) {} as NativeCalendarResult.ProbeInspection
        assertTrue(result.exactOriginal); assertFalse(result.qualifiedReceipt)
        assertEquals("UNCERTAIN",row().state)
    }
    @Test fun failedRestorePreservesBackupAndKnownUriWithoutBlindCleanup()=runBlocking {
        fixture.transactional=false
        val r=review()
        fixture.beforeUpdate={ values -> if(values?.getAsString(E.TITLE)==original.fields.title) throw OperationApplicationException("restore failed") }
        assertTrue(qualification.run(caller,r.digest) {} is NativeCalendarResult.Uncertain)
        assertEquals(r.marker,read().fields.title); assertEquals(1,fixture.batches)
        assertNotNull(row().eventUri)
        assertEquals(original.fields.title,org.json.JSONObject(row().expectedJson).getJSONObject("original").getString(E.TITLE))
        assertFalse(qualification.qualified())
    }
    @Test fun concurrentEditBeforeRollbackIsNotOverwritten()=runBlocking {
        val r=review()
        fixture.beforeBatch={ if(fixture.batches==2) fixture.db.execSQL("UPDATE events SET description='concurrent edit'") }
        assertTrue(qualification.run(caller,r.digest) {} is NativeCalendarResult.Uncertain)
        assertEquals("concurrent edit",read().snapshot[E.DESCRIPTION]); assertFalse(qualification.qualified())
    }
    @Test fun providerIdentityChangingInsidePositiveBatchCannotQualify()=runBlocking {
        val r=review(); fixture.beforeBatch={ identity="replacement" }
        assertTrue(qualification.run(caller,r.digest) {} is NativeCalendarResult.Uncertain)
        assertEquals(1,fixture.batches); assertEquals("UNCERTAIN",row().state); assertFalse(qualification.qualified())
    }
    @Test fun lateCallbackAfterOriginalGuardRevokedCannotRunRollbackOrActivate()=runBlocking {
        var active=true
        val r=review { check(active) }
        fixture.beforeBatch={ active=false }
        assertTrue(qualification.run(caller,r.digest) {} is NativeCalendarResult.Uncertain)
        assertEquals(1,fixture.batches); assertFalse(qualification.qualified()); assertEquals("UNCERTAIN",row().state)
    }
    @Test fun cancelBeforeDispatchAndOneUsePreventsReplay()=runBlocking {
        val r=review(); qualification.invalidate(caller.workflow)
        assertTrue(runCatching { qualification.run(caller,r.digest) {} }.isFailure)
        assertEquals(0,fixture.batches); assertNull(database.calendarOperationDao().forWorkflow(caller.workflow,caller.thread))
    }
    @Test fun actualCancellationDuringPositiveBatchNeverQualifies()=runBlocking {
        val owner=Job(); val r=review { owner.ensureActive() }
        fixture.beforeBatch={ owner.cancel() }
        assertTrue(runCatching { withContext(owner) { qualification.run(caller,r.digest) { owner.ensureActive() } } }.isFailure)
        assertEquals(1,fixture.batches); assertEquals("UNCERTAIN",row().state); assertFalse(qualification.qualified())
    }
    @Test fun expiryAfterPositiveControlRefusesRollback()=runBlocking {
        val r=review(); fixture.beforeBatch={ clock+=NativeCalendarPolicy.TTL }
        assertTrue(qualification.run(caller,r.digest) {} is NativeCalendarResult.Uncertain)
        assertEquals(1,fixture.batches); assertFalse(qualification.qualified())
    }
    @Test fun wrongThreadGenerationDigestAndPersonalRecordCannotApprove()=runBlocking {
        assertTrue(runCatching { qualification.prepare(caller,calendar,original.copy(fields=original.fields.copy(title="Personal event"))) {} }.isFailure)
        val r=review()
        assertTrue(runCatching { qualification.run(caller.copy(thread="other"),r.digest) {} }.isFailure)
        assertEquals(0,fixture.batches)
        val second=review()
        assertTrue(runCatching { qualification.run(caller.copy(generation=13),second.digest) {} }.isFailure)
        val third=review()
        assertTrue(runCatching { qualification.run(caller,third.digest+"x") {} }.isFailure)
        assertEquals(0,fixture.batches)
    }
    @Test fun invalidPositiveResultCountsDoNotPermitRollbackOrQualification()=runBlocking {
        fixture.corruptPositiveCounts=true
        val r=review()
        assertTrue(qualification.run(caller,r.digest) {} is NativeCalendarResult.Uncertain)
        assertEquals(1,fixture.batches); assertEquals(original,read()); assertFalse(qualification.qualified())
    }
    @Test fun clearingNativeScopeDuringDispatchFencesLateCompletion()=runBlocking {
        val r=review(); fixture.beforeBatch={ qualification.clear() }
        assertTrue(qualification.run(caller,r.digest) {} is NativeCalendarResult.Uncertain)
        assertEquals(1,fixture.batches); assertFalse(qualification.qualified()); assertEquals("UNCERTAIN",row().state)
    }
    @Test fun accountChangeBetweenPreflightAndBatchRefusesQualification()=runBlocking {
        val r=review()
        fixture.beforeBatch={ fixture.db.execSQL("UPDATE calendars SET account_name='replacement' WHERE _id=42") }
        assertTrue(qualification.run(caller,r.digest) {} is NativeCalendarResult.Uncertain)
        assertEquals(1,fixture.batches); assertFalse(qualification.qualified()); assertEquals("UNCERTAIN",row().state)
    }
    @Test fun newerUncertainCheckSupersedesOlderQualifiedReceipt()=runBlocking {
        val r=review(); assertTrue(qualification.run(caller,r.digest) {} is NativeCalendarResult.ProbeVerified)
        val secondCaller=caller.copy(workflow="second-probe")
        val second=qualification.prepare(secondCaller,calendar,original) {}
        fixture.beforeBatch={ throw OperationApplicationException("early failure") }
        assertTrue(qualification.run(secondCaller,second.digest) {} is NativeCalendarResult.Uncertain)
        assertFalse(journal.trustedReceipt(identity))
        qualification.loadReceipt {}; assertFalse(qualification.qualified())
    }
    @Test fun exactSentinelMessageRequiredNotSubstringOrGenericError() {
        val r=review()
        val exact="Found value ${r.marker} when expected ${r.failureToken} for column title"
        assertTrue(CalendarProbePolicy.isFinalFailure(exact,r))
        assertFalse(CalendarProbePolicy.isFinalFailure("prefix $exact",r))
        assertFalse(CalendarProbePolicy.isFinalFailure("Expected 1 row but actual 0",r))
    }
    @Test fun suspendedOldReceiptCannotReactivateAfterAnotherControllersFailedProbe()=runBlocking {
        val r=review(); assertTrue(qualification.run(caller,r.digest) {} is NativeCalendarResult.ProbeVerified)
        val readObserved=CompletableDeferred<Unit>(); val resumeRead=CompletableDeferred<Unit>()
        var hold=false
        val suspendedJournal=object: CalendarProbeJournal by journal {
            override suspend fun trustedReceipt(identity: String): Boolean {
                val observed=journal.trustedReceipt(identity) // actual Room latest receipt read
                if(hold) { hold=false; readObserved.complete(Unit); resumeRead.await() }
                return observed
            }
        }
        val older=CalendarQualification(provider,suspendedJournal) { clock }
        qualification=older // actual provider gate belongs to controller A
        older.loadReceipt {}; assertTrue(older.qualified())
        val service=NativeCalendarService(provider,RoomCalendarJournal(database),older::requireLatest,{clock})
        val writeCaller=caller.copy(workflow="ordinary-write")
        val writeReview=service.prepare(writeCaller,calendar,original.fields.copy(title="Never dispatch"),original) {}
        com.unoone.agent.conversation.WorkflowReservationStore.checkpoint(database,
            com.unoone.agent.storage.entity.ConversationWorkflowEntity(writeCaller.workflow,writeCaller.thread,"LOCAL_CALENDAR_WRITE",writeCaller.revision,"RESERVED","","",clock)) {}
        hold=true
        val a=async { older.loadReceipt {} }
        readObserved.await()
        // A different controller shares the durable journal, not A's UI cache or mutex.
        val newer=CalendarQualification(provider,journal) { clock }
        val bCaller=caller.copy(workflow="new-failed-probe")
        val b=newer.prepare(bCaller,calendar,original) {}
        fixture.beforeBatch={ throw OperationApplicationException("actual failed batch") }
        assertTrue(newer.run(bCaller,b.digest) {} is NativeCalendarResult.Uncertain)
        assertFalse(journal.trustedReceipt(identity)); assertFalse(older.qualified())
        val batches=fixture.batches
        resumeRead.complete(Unit); a.await()
        assertFalse(older.qualified()); assertFalse(newer.qualified())
        assertTrue(runCatching { service.prepare(writeCaller,calendar,original.fields,original) {} }.isFailure)
        assertTrue(runCatching { service.commit(writeCaller,writeReview.digest) {} }.isFailure)
        assertEquals(batches,fixture.batches); assertEquals(original,read())
    }
    @Test fun ordinaryPrepareAndCommitReadActualLatestEvidenceNotJustCachedQualification()=runBlocking {
        val r=review(); assertTrue(qualification.run(caller,r.digest) {} is NativeCalendarResult.ProbeVerified)
        val service=NativeCalendarService(provider,RoomCalendarJournal(database),qualification::requireLatest,{clock})
        val w=caller.copy(workflow="ordinary-before-durable-change")
        val prepared=service.prepare(w,calendar,original.fields.copy(title="Never dispatch"),original) {}
        // Durable newer uncertainty (e.g. another owner/process), with no cache notification.
        val p=qualification.prepare(caller.copy(workflow="durable-new-attempt"),calendar,original) {}
        journal.reserve(com.unoone.agent.storage.entity.CalendarOperationEntity(p.base.operation,p.base.caller.workflow,p.base.caller.thread,p.digest,"UNCERTAIN",
            android.content.ContentUris.withAppendedId(E.CONTENT_URI,original.id).toString(),CalendarProbePolicy.evidence(p,"RESERVED_BEFORE_DISPATCH").toString(),clock),p) {}
        assertTrue(qualification.qualified()) // deliberately stale UI cache, never sufficient
        val batches=fixture.batches
        assertTrue(runCatching { service.commit(w,prepared.digest) {} }.isFailure)
        assertFalse(qualification.qualified())
        assertTrue(runCatching { service.prepare(w,calendar,original.fields,original) {} }.isFailure)
        assertEquals(batches,fixture.batches)
    }

}
