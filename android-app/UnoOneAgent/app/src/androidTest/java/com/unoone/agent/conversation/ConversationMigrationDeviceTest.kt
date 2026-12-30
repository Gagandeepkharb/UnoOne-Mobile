package com.unoone.agent.conversation

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.unoone.agent.storage.db.UnoOneDatabase
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** Android SQLite extension of audit #18 storage evidence only. NOT live account/model/E2E qualification. */
@RunWith(AndroidJUnit4::class)
class ConversationMigrationDeviceTest {
    @Test fun case18AdditiveMigrationPreservesExistingRowsAndStoresOnlyInertColumns() {
        val context=ApplicationProvider.getApplicationContext<Context>()
        val name="conversation-migration-${UUID.randomUUID()}.db"
        fun helper(version: Int)=FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(name)
                .callback(object: SupportSQLiteOpenHelper.Callback(version) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL("CREATE TABLE sentinel (id TEXT PRIMARY KEY NOT NULL, content TEXT NOT NULL)")
                        db.execSQL("INSERT INTO sentinel VALUES ('existing','must survive')")
                    }
                    override fun onUpgrade(db: SupportSQLiteDatabase,oldVersion:Int,newVersion:Int) {
                        assertEquals(10,oldVersion); assertEquals(11,newVersion)
                        UnoOneDatabase.MIGRATION_10_11.migrate(db)
                    }
                }).build())
        try {
            helper(10).use { it.writableDatabase }
            helper(11).use { h ->
                val db=h.writableDatabase
                db.query("SELECT content FROM sentinel WHERE id='existing'").use { assertTrue(it.moveToFirst()); assertEquals("must survive",it.getString(0)) }
                fun columns(table:String): Set<String> {
                    val names=mutableSetOf<String>()
                    db.query("PRAGMA table_info($table)").use { while(it.moveToNext()) names += it.getString(1) }
                    return names
                }
                assertEquals(setOf("id","threadId","kind","revision","checkpoint","taskId","sourceDigest","updatedAt"),columns("conversation_workflows"))
                assertEquals(setOf("operationId","workflowId","threadId","reviewDigest","state","eventUri","expectedJson","createdAt"),columns("calendar_operations"))
                db.query("SELECT count(*) FROM calendar_operations").use { assertTrue(it.moveToFirst()); assertEquals(0,it.getInt(0)) }
                assertEquals(setOf("workflowId","stepId","kind","receiptId","status","reviewDigest","observedAt"),columns("workflow_step_links"))
                db.query("PRAGMA foreign_key_list(workflow_step_links)").use {
                    assertEquals(1,it.count); assertTrue(it.moveToFirst())
                    assertEquals("conversation_workflows",it.getString(it.getColumnIndexOrThrow("table")))
                    assertEquals("workflowId",it.getString(it.getColumnIndexOrThrow("from")))
                    assertEquals("id",it.getString(it.getColumnIndexOrThrow("to")))
                    assertEquals("NO ACTION",it.getString(it.getColumnIndexOrThrow("on_delete")))
                }
                db.query("SELECT name FROM sqlite_master WHERE type='trigger' AND (tbl_name='conversation_workflows' OR tbl_name='workflow_step_links' OR tbl_name='calendar_operations')").use { assertFalse("No shared-vault outbox hooks",it.moveToFirst()) }
            }
        } finally { context.deleteDatabase(name) }
    }
}
