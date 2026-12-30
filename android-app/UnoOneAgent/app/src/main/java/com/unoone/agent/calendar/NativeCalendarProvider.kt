package com.unoone.agent.calendar

import android.Manifest
import android.content.*
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.provider.CalendarContract
import android.provider.CalendarContract.Events as E
import android.provider.CalendarContract.Calendars as C
import android.provider.CalendarContract.Attendees as A
import androidx.core.content.ContextCompat

/** Only ordinary public CalendarContract operations. No sync-adapter flag, OAuth, private
 * columns, deep-link attribution or network client. Provider is a different transaction domain. */
internal class NativeCalendarProvider(private val resolver: ContentResolver, private val granted: (String)->Boolean, private val atomicAssertionsQualified: ()->Boolean = { false }, val identity: ()->String = { "TEST_ONLY_UNRESOLVED_PROVIDER" }) {
    constructor(context: Context, qualified: ()->Boolean = { false }): this(context.contentResolver, { ContextCompat.checkSelfPermission(context,it)==PackageManager.PERMISSION_GRANTED }, qualified, { CalendarProviderIdentity.resolve(context) })
    /** Production uses only an identity-bound native behavioral receipt. Public
     * ContentProvider.applyBatch alone has NO rollback/serializability guarantee. */
    fun requireAtomicWrites() { check(atomicAssertionsQualified()) { "This device calendar provider is not qualified for atomic calendar/account assertions; native write unavailable. Use your calendar app." } }
    fun canRead() = granted(Manifest.permission.READ_CALENDAR)
    fun canWrite() = granted(Manifest.permission.WRITE_CALENDAR)
    private fun readAccess() { check(canRead()) { "READ_CALENDAR required; availability unknown" } }
    private fun writeAccess() { readAccess(); check(canWrite()) { "WRITE_CALENDAR required; OS access is not approval" } }
    fun calendars(guard: ()->Unit): List<NativeCalendar> {
        guard(); readAccess()
        val rows=mutableListOf<NativeCalendar>()
        resolver.query(C.CONTENT_URI,arrayOf(C._ID,C.CALENDAR_DISPLAY_NAME,C.ACCOUNT_NAME,C.ACCOUNT_TYPE,C.CALENDAR_ACCESS_LEVEL),
            "${C.CALENDAR_ACCESS_LEVEL} >= ?",arrayOf(C.CAL_ACCESS_CONTRIBUTOR.toString()),"${C._ID} ASC")?.use { c ->
            check(c.count<=100) { "Too many calendars; no partial selection" }
            while(c.moveToNext()) { guard(); rows+=NativeCalendar(c.getLong(0),c.getString(1).orEmpty(),c.getString(2).orEmpty(),c.getString(3).orEmpty(),c.getInt(4)) }
            check(rows.size==c.count)
            require(rows.all { it.name.length<=512 && it.account.length<=512 && it.accountType.length<=256 })
        } ?: error("Calendar query unavailable")
        guard(); return rows
    }
    fun requireCalendar(selected: NativeCalendar, guard: ()->Unit) { require(calendars(guard).singleOrNull { it.id==selected.id }==selected) { "Selected calendar/account changed" } }
    private fun noAttendees(id: Long, guard: ()->Unit) {
        guard()
        resolver.query(A.CONTENT_URI,arrayOf(A._ID),"${A.EVENT_ID}=?",arrayOf(id.toString()),null)?.use { require(it.count==0 && !it.moveToFirst()) { "Attendee/invitation edits unsupported" } }
            ?: error("Cannot verify attendee absence")
    }
    private fun event(c: Cursor): NativeEvent {
        val snapshot=EVENT_COLUMNS.associateWith { name -> c.getColumnIndexOrThrow(name).let { if(c.isNull(it)) null else c.getString(it) } }
        require(snapshot.values.sumOf { it?.toByteArray()?.size ?: 0 } <= 65536) { "Oversized event; manual editor required" }
        fun number(key: String)=checkNotNull(snapshot[key]).toLong()
        require(snapshot[E.RRULE].isNullOrBlank() && snapshot[E.RDATE].isNullOrBlank() && snapshot[E.EXRULE].isNullOrBlank() && snapshot[E.EXDATE].isNullOrBlank()) { "Recurring edits unsupported" }
        require(snapshot[E.ORIGINAL_ID]==null && snapshot[E.ORIGINAL_SYNC_ID].isNullOrBlank() && snapshot[E.DURATION].isNullOrBlank()) { "Recurring exceptions unsupported" }
        require(number(E.ALL_DAY)==0L && number(E.HAS_ATTENDEE_DATA) in 0L..1L && number(E.DELETED)==0L && snapshot[E.STATUS]!=E.STATUS_CANCELED.toString()) { "Unsupported event" }
        val fields=CalendarFields(snapshot[E.TITLE].orEmpty(),number(E.DTSTART),number(E.DTEND),checkNotNull(snapshot[E.EVENT_TIMEZONE]))
        fields.validate()
        return NativeEvent(number(E._ID),number(E.CALENDAR_ID),fields,snapshot)
    }
    fun read(id: Long, calendar: NativeCalendar, guard: ()->Unit): NativeEvent {
        guard(); readAccess(); require(id>=0)
        val row=resolver.query(ContentUris.withAppendedId(E.CONTENT_URI,id),EVENT_COLUMNS,null,null,null)?.use {
            require(it.count==1 && it.moveToFirst()); event(it)
        } ?: error("Event read unavailable")
        require(row.calendarId==calendar.id); noAttendees(id,guard); guard(); return row
    }
    /** A sync-backed record with missing attendee information is not proof of no invitations.
     * Only its own-account, attendee-complete records are eligible for update. LOCAL calendars
     * have no remote attendee list; the actual native Attendees table must still be empty. */
    fun requireEditable(row: NativeEvent, calendar: NativeCalendar) {
        require(row.calendarId==calendar.id)
        val organizer=row.snapshot[E.ORGANIZER]
        require(organizer.isNullOrBlank() || organizer==calendar.account) { "Other organizer; edits unsupported" }
        if(calendar.accountType!=CalendarContract.ACCOUNT_TYPE_LOCAL) {
            require(row.snapshot[E.HAS_ATTENDEE_DATA]=="1" && organizer==calendar.account) { "Sync-backed attendee/organizer information incomplete; manual editor required" }
        }
    }
    /** Bounded selection list, only supported single timed records; unsupported rows stay absent.
     * This is not availability (recurrence and all-day busy time use Instances instead). */
    fun events(calendar: NativeCalendar, from: Long, until: Long, guard: ()->Unit): List<NativeEvent> {
        requireWindow(from,until); requireCalendar(calendar,guard); val result=mutableListOf<NativeEvent>()
        resolver.query(E.CONTENT_URI,EVENT_COLUMNS,"${E.CALENDAR_ID}=? AND ${E.DTSTART}<? AND ${E.DTEND}>? AND ${E.DELETED}=0",
            arrayOf(calendar.id.toString(),until.toString(),from.toString()),"${E.DTSTART} ASC")?.use { c ->
            require(c.count<=NativeCalendarPolicy.MAX_ROWS) { "Selection too large; narrow window" }
            while(c.moveToNext()) {
                guard()
                val row=try { event(c) } catch(_:IllegalArgumentException) { null }
                if(row!=null && runCatching { requireEditable(row,calendar) }.isSuccess) {
                    // Unknown attendee query is a failed list, never silently grant update capability.
                    val count=resolver.query(A.CONTENT_URI,arrayOf(A._ID),"${A.EVENT_ID}=?",arrayOf(row.id.toString()),null)?.use { it.count } ?: error("Attendee query failed")
                    if(count==0) result+=row
                }
            }
        } ?: error("Event list unavailable")
        guard(); return result
    }
    fun availability(calendar: NativeCalendar, from: Long, until: Long, start: Long, end: Long, guard: ()->Unit): CalendarAvailability {
        return try {
            requireWindow(from,until); requireCalendar(calendar,guard)
            val uri=CalendarContract.Instances.CONTENT_URI.buildUpon().also { ContentUris.appendId(it,from); ContentUris.appendId(it,until) }.build()
            val rows=mutableListOf<CalendarSlot>()
            resolver.query(uri,arrayOf(CalendarContract.Instances.BEGIN,CalendarContract.Instances.END,E.CALENDAR_ID,E.STATUS,E.AVAILABILITY),
                "${E.CALENDAR_ID}=?",arrayOf(calendar.id.toString()),"${CalendarContract.Instances.BEGIN} ASC")?.use { c ->
                require(c.count<=NativeCalendarPolicy.MAX_ROWS) { "Partial/oversized snapshot" }
                require(!c.extras.getBoolean("partial",false) && !c.extras.containsKey("error"))
                var seen=0
                while(c.moveToNext()) {
                    guard(); seen++; require(c.getLong(2)==calendar.id)
                    require(!c.isNull(0) && !c.isNull(1) && c.getLong(1)>c.getLong(0) && c.getLong(0)<until && c.getLong(1)>from)
                    // Unknown availability is conservatively busy. Only explicitly FREE is omitted.
                    if((c.isNull(3) || c.getInt(3)!=E.STATUS_CANCELED) && (c.isNull(4) || c.getInt(4)!=E.AVAILABILITY_FREE))
                        rows+=CalendarSlot(c.getLong(0),c.getLong(1))
                }
                require(seen==c.count)
            } ?: error("Null Instances cursor")
            guard(); NativeCalendarPolicy.availability(calendar,from,until,start,end,rows,System.currentTimeMillis())
        } catch(e: kotlinx.coroutines.CancellationException) { throw e }
        catch(_:Exception) { CalendarAvailability.Unknown("No complete bounded selected-calendar snapshot. Availability unknown; not free.") }
    }
    private fun calendarAssertion(calendar: NativeCalendar) = ContentProviderOperation.newAssertQuery(C.CONTENT_URI)
        .withSelection("${C._ID}=? AND ${C.CALENDAR_DISPLAY_NAME}=? AND ${C.ACCOUNT_NAME}=? AND ${C.ACCOUNT_TYPE}=? AND ${C.CALENDAR_ACCESS_LEVEL}=?",
            arrayOf(calendar.id.toString(),calendar.name,calendar.account,calendar.accountType,calendar.access.toString()))
        .withExpectedCount(1).build()
    fun create(calendar: NativeCalendar, fields: CalendarFields, guard: ()->Unit): Uri {
        requireAtomicWrites(); writeAccess(); requireCalendar(calendar,guard); fields.validate(); guard()
        val values=changes(fields).apply { put(E.CALENDAR_ID,calendar.id) }
        val batch=arrayListOf(calendarAssertion(calendar),ContentProviderOperation.newInsert(E.CONTENT_URI).withValues(values).build())
        guard(); requireAtomicWrites()
        val results=resolver.applyBatch(CalendarContract.AUTHORITY,batch)
        return checkNotNull(results.getOrNull(1)?.uri) { "Insert result unknown" }.also { eventId(it) }
    }
    /** Provider-side assertions + CAS, no clobbering description/location/reminders. Room reserve
     * is separate. Batch failure is uncertain; only readback can certify the local record. */
    fun update(calendar: NativeCalendar, original: NativeEvent, fields: CalendarFields, guard: ()->Unit): Uri {
        requireAtomicWrites(); writeAccess(); requireCalendar(calendar,guard); require(read(original.id,calendar,guard)==original); requireEditable(original,calendar); fields.validate()
        val uri=ContentUris.withAppendedId(E.CONTENT_URI,original.id)
        val args=mutableListOf<String>()
        val selection=original.snapshot.entries.joinToString(" AND ") { (key,value) ->
            if(value==null) "$key IS NULL" else { args+=value; "$key=?" }
        }
        val batch=arrayListOf(
            calendarAssertion(calendar),
            ContentProviderOperation.newAssertQuery(A.CONTENT_URI)
                .withSelection("${A.EVENT_ID}=?",arrayOf(original.id.toString())).withExpectedCount(0).build(),
            ContentProviderOperation.newUpdate(uri).withValues(changes(fields)).withSelection(selection,args.toTypedArray()).withExpectedCount(1).build())
        guard(); requireAtomicWrites(); resolver.applyBatch(CalendarContract.AUTHORITY,batch); return uri
    }
    /** Separate explicitly approved probe route, NEVER used by ordinary create/update. Caller
     * must have durably reserved the exact native probe review before invoking this method.
     * The final assert checks a unique impossible title; only its exact framework exception
     * proves that all preceding operations were reached. Unknown OEM errors fail closed. */
    fun probeBatch(review: CalendarProbeReview, rollback: Boolean, guard: ()->Unit): List<Int> {
        val original=checkNotNull(review.base.original)
        val calendar=review.base.calendar
        fun checkIdentity() { guard(); require(identity()==review.providerIdentity) { "Provider identity changed" } }
        checkIdentity(); writeAccess(); CalendarProbePolicy.requireDisposable(original,System.currentTimeMillis())
        requireCalendar(calendar,::checkIdentity); require(read(original.id,calendar,::checkIdentity)==original)
        requireEditable(original,calendar)
        val uri=ContentUris.withAppendedId(E.CONTENT_URI,original.id)
        fun cas(snapshot: Map<String,String?>, title: String): ContentProviderOperation {
            val args=mutableListOf<String>()
            val selection=snapshot.entries.joinToString(" AND ") { (key,value) -> if(value==null) "$key IS NULL" else { args+=value; "$key=?" } }
            return ContentProviderOperation.newUpdate(uri).withValue(E.TITLE,title)
                .withSelection(selection,args.toTypedArray()).withExpectedCount(1).build()
        }
        fun assertSnapshot(snapshot: Map<String,String?>) = ContentProviderOperation.newAssertQuery(uri)
            .withValues(ContentValues().apply { snapshot.forEach { (key,value) -> if(value==null) putNull(key) else put(key,value) } })
            .withExpectedCount(1).build()
        val marked=original.snapshot + (E.TITLE to review.marker)
        val operations=arrayListOf(calendarAssertion(calendar),
            ContentProviderOperation.newAssertQuery(A.CONTENT_URI).withSelection("${A.EVENT_ID}=?",arrayOf(original.id.toString())).withExpectedCount(0).build(),
            cas(original.snapshot,review.marker),assertSnapshot(marked))
        if(rollback) operations+=ContentProviderOperation.newAssertQuery(uri).withValue(E.TITLE,review.failureToken).withExpectedCount(1).build()
        else { operations+=cas(marked,original.fields.title); operations+=assertSnapshot(original.snapshot) }
        checkIdentity()
        try {
            val results=resolver.applyBatch(CalendarContract.AUTHORITY,operations)
            checkIdentity()
            check(!rollback) { "Intentional final assertion unexpectedly succeeded" }
            val counts=results.map { checkNotNull(it.count) }
            require(counts==listOf(1,0,1,1,1,1)) { "Unexpected positive control result counts" }
            return counts
        } catch(e: OperationApplicationException) {
            checkIdentity()
            require(rollback && CalendarProbePolicy.isFinalFailure(e.message,review)) { "Failure did not prove final probe assertion reached" }
            return emptyList() // no result array exists for a failed applyBatch; never invent counts
        }
    }
    companion object {
        val EVENT_COLUMNS=arrayOf(E._ID,E.CALENDAR_ID,E.TITLE,E.DTSTART,E.DTEND,E.EVENT_TIMEZONE,E.EVENT_END_TIMEZONE,
            E.ALL_DAY,E.RRULE,E.RDATE,E.EXRULE,E.EXDATE,E.ORIGINAL_ID,E.ORIGINAL_SYNC_ID,E.DURATION,E.HAS_ATTENDEE_DATA,
            E.DELETED,E.STATUS,E.DESCRIPTION,E.EVENT_LOCATION,E.ACCESS_LEVEL,E.AVAILABILITY,E.HAS_ALARM,E.ORGANIZER,
            E.GUESTS_CAN_MODIFY,E.GUESTS_CAN_INVITE_OTHERS,E.GUESTS_CAN_SEE_GUESTS)
        fun eventId(uri: Uri): Long {
            require(uri.scheme=="content" && uri.authority==CalendarContract.AUTHORITY && uri.pathSegments.size==2 && uri.pathSegments.first()=="events")
            return ContentUris.parseId(uri).also { require(it>=0) }
        }
        fun changes(fields: CalendarFields)=ContentValues().apply { put(E.TITLE,fields.title); put(E.DTSTART,fields.start); put(E.DTEND,fields.end); put(E.EVENT_TIMEZONE,fields.zone) }
        fun requireWindow(from: Long,until: Long) { require(from>=0 && until>from && until-from<=7*86400000L) }
    }
}
