package com.unoone.agent.di

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.unoone.agent.storage.cache.LegacyRoomSchema
import com.unoone.agent.storage.db.UnoOneDatabase
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode
import java.io.File
import java.util.UUID

/** Host SQLite + the actual Room-generated migration validator. No SQLCipher/native encryption,
 * Keystore, original-file promotion or device-test success is implied by these tests.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class PlaintextUpgradeValidationTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val early = arrayOf(UnoOneDatabase.MIGRATION_1_2, UnoOneDatabase.MIGRATION_2_3,
        UnoOneDatabase.MIGRATION_3_4, UnoOneDatabase.MIGRATION_4_5, UnoOneDatabase.MIGRATION_5_6)

    private fun file() = context.getDatabasePath("conversion-contract-${UUID.randomUUID()}.db")
        .also { it.parentFile!!.mkdirs() }

    private fun legacy(file: File, version: Int, empty: Boolean = false): Map<String, String> {
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            LegacyRoomSchema.tables.keys.forEach { db.execSQL(LegacyRoomSchema.create(it)) }
            if (version == 2) LegacyRoomSchema.indexes.forEach { db.execSQL(it.sql) }
            db.version = version
            if (!empty) {
                db.execSQL("INSERT INTO notes VALUES(7,?,?,?,?,?,NULL)", arrayOf<Any>(
                    "O'Brien; DROP TABLE notes;--", "हिन्दी\u0000tail", "", Long.MAX_VALUE - 2, -3L))
                db.execSQL("INSERT INTO notes VALUES(99,'removed','removed','',1,1,NULL)")
                db.execSQL("DELETE FROM notes WHERE id=99")
                // Include same numeric ids across kinds, both mirrorable memory kinds, all five
                // exclusions, and a disabled skill (disabled is NOT a seed exclusion).
                listOf("preference", "envobs", "outcome", "procedure_outcome", "envobs_hypo",
                    "harness_memory", "skill_usage").forEachIndexed { index, kind ->
                    db.execSQL("INSERT INTO memories VALUES(?,?,?,?,?,?)",
                        arrayOf<Any>(index + 1, "key-$index", "value-$index", kind, 11L, 12L))
                }
                db.execSQL("INSERT INTO skills VALUES(7,'custom','trigger','[]',2,0,11,12)")
                db.execSQL("INSERT INTO action_logs VALUES(8,'input','text','tool','{}',1,'failed',NULL,0,NULL,99,2)")
                db.execSQL("INSERT INTO model_metadata VALUES(3,'model','llm','/private/path','abc','present',NULL)")
            }
            assertEquals(version, PlaintextUpgradeValidation.validateLegacy(db))
            return PlaintextUpgradeValidation.fingerprints { db.rawQuery(it, null) }
        }
    }

    private fun room(file: File) = Room.databaseBuilder(context, UnoOneDatabase::class.java, file.absolutePath)
        .allowMainThreadQueries().setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
        .addMigrations(*early).build()

    private fun rejects(block: () -> Unit) {
        try { block(); fail("Corruption must be refused") } catch (_: IllegalArgumentException) { }
    }

    private fun withHead(version: Int = 2, empty: Boolean = false,
                         block: (SupportSQLiteDatabase, Map<String, String>) -> Unit) {
        val file = file()
        try {
            val expected = legacy(file, version, empty)
            val room = room(file)
            try {
                // Opening runs production migrations AND Room's generated schema validation.
                val db = room.openHelper.writableDatabase
                assertEquals(12, db.version)
                assertEquals(UnoOneDatabase.SCHEMA_HEAD, db.version)
                PlaintextUpgradeValidation.verifyHead({ db.query(it) }, expected)
                block(db, expected)
            } finally { room.close() }
        } finally { context.deleteDatabase(file.absolutePath) }
    }

    @Test fun supportedOneAndTwoReachHeadPreservingEveryOriginalColumnIdAndSequence() {
        for (version in listOf(1, 2)) withHead(version) { db, expected ->
            assertEquals(expected, PlaintextUpgradeValidation.fingerprints { db.query(it) })
            assertEquals("99", expected["sequence:notes"])
            val rows = mutableListOf<String>()
            db.query("SELECT recordKind,localId,revision,origin FROM pending_writes ORDER BY recordKind,localId").use {
                while (it.moveToNext()) rows.add("${it.getString(0)}:${it.getLong(1)}:${it.getLong(2)}:${it.getString(3)}")
            }
            assertEquals(listOf("ENVOBS:2:1:FRESH", "MEMORY:1:1:FRESH", "NOTE:7:1:FRESH", "SKILL:7:1:FRESH"), rows)
            for (table in listOf("conversation_turns", "conversation_threads", "scheduled_tasks",
                "notification_events", "local_reminders", "pending_tombstones", "conversation_workflows", "workflow_step_links", "calendar_operations")) {
                db.query("SELECT count(*) FROM $table").use { assertTrue(it.moveToFirst()); assertEquals(0, it.getInt(0)) }
            }
        }
    }

    @Test fun emptySupportedSourcesHaveNoInventedOutbox() {
        for (version in listOf(1, 2)) withHead(version, empty = true) { db, _ ->
            db.query("SELECT count(*) FROM pending_writes").use { assertTrue(it.moveToFirst()); assertEquals(0, it.getInt(0)) }
        }
    }

    @Test fun originalFingerprintDetectsChangedNullableValuesIdsAndHighWaterMarks() {
        val corruptions = listOf(
            "UPDATE notes SET reminderTime=0 WHERE id=7",
            "UPDATE notes SET content='' WHERE id=7",
            "UPDATE notes SET id=8 WHERE id=7",
            "UPDATE sqlite_sequence SET seq=7 WHERE name='notes'",
            "UPDATE sqlite_sequence SET seq='invalid' WHERE name='notes'",
            "INSERT INTO sqlite_sequence(name,seq) VALUES('notes',99)",
        )
        for (sql in corruptions) withHead { db, expected ->
            db.execSQL(sql)
            rejects { PlaintextUpgradeValidation.verifyHead({ db.query(it) }, expected) }
        }
    }

    @Test fun seededOutboxMustBeAnExactFreshBijectionNotJustTheRightCount() {
        val corruptions = listOf(
            "DELETE FROM pending_writes WHERE recordKind='NOTE'",
            "UPDATE pending_writes SET recordKind='TRANSCRIPT' WHERE recordKind='NOTE'",
            "UPDATE pending_writes SET localId=3 WHERE recordKind='MEMORY'", // excluded outcome
            "UPDATE pending_writes SET origin='HISTORICAL' WHERE recordKind='NOTE'",
            "UPDATE pending_writes SET revision=2 WHERE recordKind='NOTE'",
            "UPDATE pending_writes SET recordId='not-a-uuid' WHERE recordKind='NOTE'",
            "UPDATE pending_writes SET recordId=(SELECT recordId FROM pending_writes WHERE recordKind='SKILL') WHERE recordKind='NOTE'",
            "UPDATE pending_writes SET createdAt=-1 WHERE recordKind='NOTE'",
            "INSERT INTO pending_writes(recordKind,localId,recordId,createdAt,revision,origin) VALUES('MEMORY',3,'00000000-0000-4000-a000-000000000000',1000,1,'FRESH')",
            "UPDATE notes SET vaultRecordId='unexpected-link' WHERE id=7",
            "UPDATE skills SET vaultRevision=2 WHERE id=7",
        )
        for (sql in corruptions) withHead { db, expected ->
            db.execSQL(sql)
            rejects { PlaintextUpgradeValidation.verifyHead({ db.query(it) }, expected) }
            // Resume has no in-memory source fingerprint; it must still enforce the seed contract.
            rejects { PlaintextUpgradeValidation.verifyHead({ db.query(it) }, null) }
        }
    }

    @Test fun newlyIntroducedStoresCannotContainInventedRows() {
        val insertions = listOf(
            "INSERT INTO calendar_operations VALUES('o','w','t','digest','UNCERTAIN',NULL,'{}',1)",
            "INSERT INTO conversation_workflows VALUES('w','t','LOCAL_CALENDAR_WRITE',1,'RESERVED','','',1)",
            "INSERT INTO workflow_step_links VALUES('w','calendar_write','NATIVE_CALENDAR','o','NEEDS_RECONCILIATION','digest',1)",
            "INSERT INTO conversation_turns(sessionId,role,content,inputType,createdAt) VALUES('x','user','x','text',1)",
            "INSERT INTO conversation_threads(id,title,createdAt,lastActiveAt) VALUES('x','x',1,1)",
            "INSERT INTO scheduled_tasks(id,title,instruction,nextRunAt,createdAt) VALUES('x','x','x',1,1)",
            "INSERT INTO notification_events(packageName,title,text,postedAt,receivedAt) VALUES('x','x','x',1,1)",
            "INSERT INTO pending_tombstones(vaultRecordId,recordKind,deletedAtIso,createdAt) VALUES('x','NOTE','x',1)",
            "INSERT INTO local_reminders(id,title,dueAt,zoneId,anchorDate,localTime,recurrence,state,revision,createdAt,updatedAt,outcome) VALUES('x','x',1,'UTC','2026-01-01','01:00','NONE','READY',1,1,1,'x')",
            "INSERT INTO assistant_messages(id,channel,sender,text,postedAt,seenAt,sourceEventId) VALUES('x','WHATSAPP','s','t',1,1,1)",
            "INSERT INTO assistant_run_trails(id,kind,instruction,status,receipt,startedAt,endedAt) VALUES('x','scheduled','i','FAILED','r',1,2)",
            "INSERT INTO assistant_runtime(id,waCursor,prefsJson,digestStateJson,lastSweepAt,sweeps,lastNote) VALUES('runtime',0,'{}','',1,1,'n')",
        )
        for (sql in insertions) withHead { db, expected ->
            if(sql.startsWith("INSERT INTO workflow_step_links")) db.execSQL("INSERT INTO conversation_workflows VALUES('w','t','LOCAL_CALENDAR_WRITE',1,'RESERVED','','',1)")
            db.execSQL(sql)
            rejects { PlaintextUpgradeValidation.verifyHead({ db.query(it) }, expected) }
        }
    }

    @Test fun emptyHeadStillRequiresWorkflowForeignKeyContract() = withHead { db, expected ->
        db.execSQL("DROP TABLE workflow_step_links")
        db.execSQL("CREATE TABLE workflow_step_links (workflowId TEXT NOT NULL, stepId TEXT NOT NULL, kind TEXT NOT NULL, receiptId TEXT NOT NULL, status TEXT NOT NULL, reviewDigest TEXT NOT NULL, observedAt INTEGER NOT NULL, PRIMARY KEY(workflowId,stepId))")
        rejects { PlaintextUpgradeValidation.verifyHead({ db.query(it) },expected) }
    }

    @Test fun headGateRejectsOldVersionExtraTableAndMissingLatestColumn() {
        for (sql in listOf("PRAGMA user_version=9", "CREATE TABLE unexpected(id INTEGER)",
            "ALTER TABLE local_reminders RENAME COLUMN outcome TO unexpected", "ALTER TABLE calendar_operations RENAME COLUMN eventUri TO unexpected")) withHead { db, expected ->
            db.execSQL(sql)
            rejects { PlaintextUpgradeValidation.verifyHead({ db.query(it) }, expected) }
        }
    }

    @Test fun exactLegacyAcceptanceStillRefusesUntrustedDdlAndIndexes() {
        for (sql in listOf("CREATE TABLE unexpected(id INTEGER)",
            "CREATE TRIGGER malicious AFTER INSERT ON notes BEGIN DELETE FROM notes; END",
            "CREATE INDEX extra_index ON notes(content)",
            "ALTER TABLE notes ADD COLUMN extra TEXT", "DROP INDEX index_notes_title")) {
            val file = file()
            try {
                legacy(file, 2)
                SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
                    db.execSQL(sql)
                    // The unknown-index branch deliberately uses single{}, which also fails closed.
                    var refused = false
                    try { PlaintextUpgradeValidation.validateLegacy(db) } catch (_: RuntimeException) { refused = true }
                    assertTrue("Exact legacy validation must reject $sql", refused)
                }
            } finally { context.deleteDatabase(file.absolutePath) }
        }
    }

    @Test fun roomGeneratedValidatorRejectsBrokenHeadShapeDuringMigration() {
        val file = file()
        try {
            legacy(file, 2)
            val invalid = Room.databaseBuilder(context, UnoOneDatabase::class.java, file.absolutePath)
                .allowMainThreadQueries().addMigrations(*early,
                    object : androidx.room.migration.Migration(2, UnoOneDatabase.SCHEMA_HEAD) {
                        override fun migrate(db: SupportSQLiteDatabase) { /* Deliberately incomplete. */ }
                    }).build()
            try {
                var refused = false
                try { invalid.openHelper.writableDatabase } catch (_: IllegalStateException) { refused = true }
                assertTrue("Real Room structural validation must stay enabled", refused)
            } finally { invalid.close() }
        } finally { context.deleteDatabase(file.absolutePath) }
    }

    @Test fun actualRoomTenToTwelvePreservesAllExistingTablesAndSequencesAcrossReopen() {
        val file = file()
        try {
            // Build a real v10 SQLite database with production migrations, not a handwritten hash
            // or a current schema relabelled v10. Room then opens it at 12 and validates the result.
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
                    assertEquals(12, db.version)
                    val after = snapshot(db)
                    val added=setOf("conversation_workflows","workflow_step_links","calendar_operations",
                        "assistant_messages","assistant_run_trails","assistant_runtime")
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

    @Test fun actualRoomElevenToTwelveCreatesAssistantStoresAndPreservesExistingRows() {
        val file = file()
        try {
            // Build a REAL v11 SQLite database by running the production migrations through 10
            // plus MIGRATION_10_11, then let Room open it at 12 and validate the result. Seeded
            // rows prove nothing existing is rewritten; the assistant stores must arrive EMPTY
            // (no invented memory, trail or runtime row).
            val helper = FrameworkSQLiteOpenHelperFactory().create(SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(file.absolutePath).callback(object : SupportSQLiteOpenHelper.Callback(11) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        LegacyRoomSchema.tables.keys.forEach { db.execSQL(LegacyRoomSchema.create(it)) }
                        (early.toList() + listOf(UnoOneDatabase.MIGRATION_6_7, UnoOneDatabase.MIGRATION_7_8,
                            UnoOneDatabase.MIGRATION_8_9, UnoOneDatabase.MIGRATION_9_10,
                            UnoOneDatabase.MIGRATION_10_11)).forEach { it.migrate(db) }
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
                        db.execSQL("INSERT INTO conversation_workflows(\"id\",threadId,kind,revision,checkpoint,taskId,sourceDigest,updatedAt) VALUES('w','t','LOCAL_CALENDAR_WRITE',1,'RESERVED','','',1)")
                        db.execSQL("INSERT INTO calendar_operations(operationId,workflowId,threadId,reviewDigest,state,eventUri,expectedJson,createdAt) VALUES('o','w','t','digest','UNCERTAIN',NULL,'{}',1)")
                        db.execSQL("INSERT INTO workflow_step_links(workflowId,stepId,kind,receiptId,status,reviewDigest,observedAt) VALUES('w','calendar_write','NATIVE_CALENDAR','o','NEEDS_RECONCILIATION','digest',1)")
                        db.execSQL("INSERT INTO pending_tombstones(vaultRecordId,recordKind,deletedAtIso,createdAt,revision,origin) VALUES('deleted','NOTE','old',1,4,'HISTORICAL')")
                        db.execSQL("UPDATE pending_writes SET origin='HISTORICAL',revision=4 WHERE recordKind='NOTE'")
                        db.execSQL("UPDATE sqlite_sequence SET seq=999 WHERE name='notes'")
                    }
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = error("fixture must create")
                }).build())
            val before: Map<String, List<List<Any?>>>
            try {
                val db = helper.writableDatabase
                assertEquals(11, db.version)
                before = snapshot(db)
                assertTrue(before.containsKey("local_reminders"))
                assertFalse(before.containsKey("assistant_messages"))
                assertFalse(before.containsKey("assistant_run_trails"))
                assertFalse(before.containsKey("assistant_runtime"))
            } finally { helper.close() }
            repeat(2) {
                val room = room(file)
                try {
                    val db = room.openHelper.writableDatabase
                    assertEquals(12, db.version)
                    val after = snapshot(db)
                    val added = setOf("assistant_messages", "assistant_run_trails", "assistant_runtime")
                    assertEquals(before, after.filterKeys { it !in added })
                    added.forEach { assertEquals(emptyList<List<Any?>>(), after[it]) }
                    db.query("PRAGMA index_info(index_assistant_messages_sourceEventId)").use { rows ->
                        val names = mutableListOf<String>()
                        while (rows.moveToNext()) names.add(rows.getString(2))
                        assertEquals(listOf("sourceEventId"), names)
                    }
                    db.query("SELECT seq FROM sqlite_sequence WHERE name='notes'").use {
                        assertTrue(it.moveToFirst()); assertEquals(999, it.getLong(0))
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
