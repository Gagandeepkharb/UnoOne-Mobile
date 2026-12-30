package com.unoone.agent.storage.db

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode
import java.io.File

/** Cross-check the acceptance-gate constant against independent compiler output and an actual
 * generated Room open. @Database has CLASS retention: comparing SCHEMA_HEAD to itself, or only
 * pinning a literal, cannot detect an annotation/acceptance-gate mismatch.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class SchemaHeadConsistencyTest {
    @Test fun shippedHeadTwelveMatchesGeneratedRoomAndItsExportedSchema() {
        assertEquals(12, UnoOneDatabase.SCHEMA_HEAD)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val room = Room.inMemoryDatabaseBuilder(context, UnoOneDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            val db = room.openHelper.writableDatabase
            assertEquals(UnoOneDatabase.SCHEMA_HEAD, db.version)
            db.query("PRAGMA foreign_key_list(workflow_step_links)").use {
                assertEquals(1,it.count); assertTrue(it.moveToFirst())
                assertEquals("conversation_workflows",it.getString(it.getColumnIndexOrThrow("table")))
                assertEquals("NO ACTION",it.getString(it.getColumnIndexOrThrow("on_delete")))
            }
            val schemaDir = listOf(File("schemas/com.unoone.agent.storage.db.UnoOneDatabase"),
                File("storage/schemas/com.unoone.agent.storage.db.UnoOneDatabase"))
                .firstOrNull { it.isDirectory }
            assertNotNull("KSP must export the real schema (room.schemaLocation)", schemaDir)
            val exported = schemaDir!!.listFiles()!!.mapNotNull { file ->
                file.name.removeSuffix(".json").toIntOrNull()?.let { it to file }
            }.maxByOrNull { it.first }
            assertNotNull("Missing compiler-exported schema", exported)
            assertEquals(db.version, exported!!.first)
            val schema = JSONObject(exported.second.readText()).getJSONObject("database")
            assertEquals(db.version, schema.getInt("version"))
            val identity = db.query("SELECT identity_hash FROM room_master_table WHERE id=42").use {
                assertTrue(it.moveToFirst()); it.getString(0)
            }
            assertEquals("Export must belong to this generated Room implementation", schema.getString("identityHash"), identity)
            val entities = schema.getJSONArray("entities")
            assertTrue((0 until entities.length()).any {
                entities.getJSONObject(it).getString("tableName") == "local_reminders"
            })
            // The v12 additive migration (assistant lane) must export all three new stores.
            listOf("assistant_messages", "assistant_run_trails", "assistant_runtime").forEach { table ->
                assertTrue("exported schema missing $table", (0 until entities.length()).any {
                    entities.getJSONObject(it).getString("tableName") == table
                })
            }
        } finally { room.close() }
    }
}
