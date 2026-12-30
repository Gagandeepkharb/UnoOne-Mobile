package com.unoone.agent.calendar

import android.content.*
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.provider.CalendarContract
import android.provider.CalendarContract.Events as E
import android.provider.CalendarContract.Calendars as C
import java.util.ArrayList

/** Real SQLite behind ContentResolver for contract tests; not a claim about a phone/OEM provider. */
class CalendarSqliteProvider: ContentProvider() {
    lateinit var db: SQLiteDatabase
    var transactional=true
    var batches=0
    var corruptPositiveCounts=false
    var beforeUpdate: ((ContentValues?) -> Unit)?=null
    var inserts=0
    var beforeInsert: (() -> Unit)?=null
    var beforeBatch: (() -> Unit)?=null
    var throwAfterInsert=false
    var returnNullInstances=false
    var deny=false
    override fun onCreate(): Boolean {
        db=SQLiteDatabase.create(null)
        db.execSQL("CREATE TABLE calendars (_id INTEGER PRIMARY KEY, calendar_displayName TEXT, account_name TEXT, account_type TEXT, calendar_access_level INTEGER)")
        db.execSQL("INSERT INTO calendars VALUES(42,'Chosen','local@example.test','LOCAL',700)")
        db.execSQL("INSERT INTO calendars VALUES(98,'Other','other@example.test','LOCAL',700)")
        db.execSQL("INSERT INTO calendars VALUES(99,'Read only','readonly@example.test','LOCAL',200)")
        val numbers=setOf(E.CALENDAR_ID,E.DTSTART,E.DTEND,E.ALL_DAY,E.ORIGINAL_ID,E.HAS_ATTENDEE_DATA,E.DELETED,E.STATUS,E.ACCESS_LEVEL,E.AVAILABILITY,E.HAS_ALARM,E.GUESTS_CAN_MODIFY,E.GUESTS_CAN_INVITE_OTHERS,E.GUESTS_CAN_SEE_GUESTS)
        db.execSQL("CREATE TABLE events ("+NativeCalendarProvider.EVENT_COLUMNS.joinToString { c ->
            when(c) { E._ID -> "$c INTEGER PRIMARY KEY AUTOINCREMENT"; in numbers -> "$c INTEGER"+if(c in setOf(E.ALL_DAY,E.HAS_ATTENDEE_DATA,E.DELETED,E.HAS_ALARM)) " DEFAULT 0" else ""; else -> "$c TEXT" }
        }+")")
        db.execSQL("CREATE TABLE attendees (_id INTEGER PRIMARY KEY AUTOINCREMENT,event_id INTEGER)")
        return true
    }
    private fun selection(uri: Uri, where: String?) = listOfNotNull(where,uri.pathSegments.getOrNull(1)?.takeIf { uri.pathSegments.size==2 }?.toLongOrNull()?.let { "_id=$it" }).joinToString(" AND ").ifBlank { null }
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? {
        if(deny) throw SecurityException("denied")
        if(uri.pathSegments.first()=="instances") {
            if(returnNullInstances) return null
            val from=uri.pathSegments[uri.pathSegments.size-2].toLong(); val end=uri.lastPathSegment!!.toLong()
            return db.rawQuery("SELECT dtstart AS begin, dtend AS end, calendar_id, eventStatus, availability FROM events WHERE ($selection) AND dtstart<$end AND dtend>$from ORDER BY dtstart",selectionArgs)
        }
        return db.query(uri.pathSegments.first(),projection,this.selection(uri,selection),selectionArgs,null,null,sortOrder)
    }
    override fun insert(uri: Uri, values: ContentValues?): Uri {
        if(deny) throw SecurityException("denied")
        beforeInsert?.invoke(); inserts++
        val id=db.insertOrThrow(uri.pathSegments.first(),null,values)
        if(throwAfterInsert) error("Simulated provider failure after write before returning URI")
        return ContentUris.withAppendedId(uri,id)
    }
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int {
        if(deny) throw SecurityException("denied")
        beforeUpdate?.invoke(values)
        return db.update(uri.pathSegments.first(),values,this.selection(uri,selection),selectionArgs)
    }
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?)=error("Delete not supported")
    override fun getType(uri: Uri)="vnd.android.cursor.item/event"
    override fun applyBatch(operations: ArrayList<ContentProviderOperation>): Array<ContentProviderResult> {
        batches++; beforeBatch?.invoke()
        if(!transactional) return super.applyBatch(operations)
        db.beginTransaction()
        try { return super.applyBatch(operations).also { results ->
            if(corruptPositiveCounts && operations.size==6) results[0]=ContentProviderResult(2)
            db.setTransactionSuccessful()
        } } finally { db.endTransaction() }
    }
}
