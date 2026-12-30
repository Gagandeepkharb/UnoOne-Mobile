package com.unoone.agent.calendar

import android.content.Context
import android.database.Cursor
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.unoone.agent.storage.cache.LegacyRoomSchema
import com.unoone.agent.storage.db.UnoOneDatabase
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** Real old-10 SQLite → generated Room-11 migration, all old rows/sequences preserved.
 * This authored device test is not a claim of a device run or SQLCipher qualification. */
@RunWith(AndroidJUnit4::class)
class NativeCalendarMigrationDeviceTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val early = arrayOf(UnoOneDatabase.MIGRATION_1_2, UnoOneDatabase.MIGRATION_2_3,
        UnoOneDatabase.MIGRATION_3_4, UnoOneDatabase.MIGRATION_4_5, UnoOneDatabase.MIGRATION_5_6)
    private fun file() = context.getDatabasePath("calendar-head-${UUID.randomUUID()}.db").also { it.parentFile!!.mkdirs() }
    private fun room(file: File) = Room.databaseBuilder(context, UnoOneDatabase::class.java, file.absolutePath)
        .allowMainThreadQueries().setJournalMode(RoomDatabase.JournalMode.TRUNCATE).addMigrations(*early).build()
    @Test fun actualRoomTenToElevenPreservesAllExistingTablesAndSequencesAcrossReopen() {
        val file = file()
        try {
            // Build a real v10 SQLite database with production migrations, not a handwritten hash
            // or a current schema relabelled v10. Room then opens it at 11 and validates the result.
            val helper = FrameworkSQLiteOpenHelperFactory().create(SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(file.absolutePath).callback(object : SupportSQLiteOpenHelper.Callback(10) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        LegacyRoomSchema.tables.keys.forEach { db.execSQL(LegacyRoomSchema.create(it)) }
                        (early.toList() + listOf(UnoOneDatabase.MIGRATION_6_7, UnoOneDatabase.MIGRATION_7_8,
                            UnoOneDatabase.MIGRATION_8_9, UnoOneDatabase.MIGRATION_9_10)).forEach { it.migrate(db) }
                        db.execSQL("INSERT INTO local_reminders VALUES('r','keep',100,'UTC','2027-01-01','01:00','NONE','READY',1,1,2,NULL,NULL,NULL,'saved locally')")
                        db.execSQL("INSERT INTO notes(id,title,content,tags,createdAt,updatedAt) VALUES(7,'keep','exact','',1,2)")
                        db.execSQL("INSERT INTO memories(id,`key`,value,type,createdAt,updatedAt) VALUES(4,'keep','exact','preference',1,2)")
                        db.execSQL("INSERT INTO skills(id,name,triggerPhrases,stepsJson,riskLevel,enabled,createdAt,updatedAt) VALUES(9,'keep','trigger','[]',1,0,1,2)")
                        db.execSQL("INSERT INTO action_logs VALUES(8,'input','text','tool','{}',1,'failed',NULL,0,NULL,99,2)")
                        db.execSQL("INSERT INTO model_metadata VALUES(3,'model','llm','/private/path','abc','present',NULL)")
                        db.execSQL("INSERT INTO conversation_threads VALUES('t','keep',1,2,0)")
                        db.execSQL("INSERT INTO conversation_turns(sessionId,threadId,role,content,inputType,createdAt) VALUES('s','t','user','keep','text',1)")
                        db.execSQL("INSERT INTO scheduled_tasks VALUES('s','keep','keep',100,200,0,1,2,'INTERRUPTED','never replay')")
                        db.execSQL("INSERT INTO notification_events VALUES(11,'pkg','keep','exact',1,2)")
                        db.execSQL("INSERT INTO pending_tombstones(vaultRecordId,recordKind,deletedAtIso,createdAt,revision,origin) VALUES('deleted','NOTE','old',1,4,'HISTORICAL')")
                        db.execSQL("UPDATE pending_writes SET origin='HISTORICAL',revision=4 WHERE recordKind='NOTE'")
                        db.execSQL("UPDATE sqlite_sequence SET seq=999 WHERE name='notes'")
                    }
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = error("fixture must create")
                }).build())
            val before: Map<String, List<List<Any?>>>
            try {
                val db = helper.writableDatabase
                assertEquals(10, db.version)
                before = snapshot(db)
                assertTrue(before.containsKey("local_reminders"))
                assertFalse(before.containsKey("calendar_operations"))
            } finally { helper.close() }
            repeat(2) {
                val room = room(file)
                try {
                    val db = room.openHelper.writableDatabase
                    assertEquals(11, db.version)
                    val after = snapshot(db)
                    val added=setOf("conversation_workflows","workflow_step_links","calendar_operations")
                    assertEquals(before, after.filterKeys { it !in added })
                    added.forEach { assertEquals(emptyList<List<Any?>>(),after[it]) }
                    db.query("SELECT name FROM sqlite_master WHERE type='trigger' AND tbl_name='calendar_operations'").use { assertFalse(it.moveToFirst()) }
                    db.query("PRAGMA index_info(index_local_reminders_state_dueAt)").use { rows ->
                        val names = mutableListOf<String>()
                        while (rows.moveToNext()) names.add(rows.getString(2))
                        assertEquals(listOf("state", "dueAt"), names)
                    }
                } finally { room.close() }
            }
        } finally { context.deleteDatabase(file.absolutePath) }
    }

    private fun snapshot(db: SupportSQLiteDatabase): Map<String, List<List<Any?>>> {
        val tables = mutableListOf<String>()
        db.query("SELECT name FROM sqlite_master WHERE type='table' AND name NOT IN ('android_metadata','room_master_table') ORDER BY name").use {
            while (it.moveToNext()) tables.add(it.getString(0))
        }
        return tables.associateWith { table ->
            val rows = mutableListOf<List<Any?>>()
            db.query("SELECT * FROM `$table` ORDER BY ${if (table == "sqlite_sequence") "name" else "1"}").use { cursor ->
                while (cursor.moveToNext()) rows.add((0 until cursor.columnCount).map { index ->
                    when (cursor.getType(index)) {
                        Cursor.FIELD_TYPE_NULL -> null
                        Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(index)
                        Cursor.FIELD_TYPE_STRING -> cursor.getString(index)
                        else -> error("Unexpected fixture storage class")
                    }
                })
            }
            rows
        }
    }
}
