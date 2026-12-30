package com.unoone.agent.storage.db

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import com.unoone.agent.storage.entity.PendingTombstoneEntity
import com.unoone.agent.storage.entity.PendingWriteEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

// Frozen v7 shapes (VaultOutboxMigrationTest pattern): a generated Room v7
// database opens the REAL MIGRATION_7_8, so the v7→v8 conversation-thread
// migration is validated against Room's own schema engine, not just SQL text.
@Entity(tableName = "notes", indices = [Index("title"), Index("tags"), Index("createdAt")])
data class SevenNote(
    @PrimaryKey(autoGenerate = true) val id: Long = 0, val title: String, val content: String,
    val tags: String = "", val createdAt: Long = 1, val updatedAt: Long = 1, val reminderTime: Long? = null,
    val vaultRecordId: String? = null,
    @androidx.room.ColumnInfo(defaultValue = "1") val vaultRevision: Int = 1,
)
@Entity(tableName = "skills", indices = [Index("name", unique = true)])
data class SevenSkill(
    @PrimaryKey(autoGenerate = true) val id: Long = 0, val name: String,
    val triggerPhrases: String, val stepsJson: String, val riskLevel: Int = 0,
    val enabled: Boolean = true, val createdAt: Long = 1, val updatedAt: Long = 1,
    val vaultRecordId: String? = null, val vaultRevision: Int = 1,
)
@Entity(tableName = "memories", indices = [Index("key", unique = true), Index("type")])
data class SevenMemory(
    @PrimaryKey(autoGenerate = true) val id: Long = 0, val key: String, val value: String,
    val type: String = "general", val createdAt: Long = 1, val updatedAt: Long = 1,
    val vaultRecordId: String? = null, val vaultRevision: Int = 1,
)
@Entity(tableName = "action_logs", indices = [Index("status"), Index("createdAt")])
data class SevenActionLog(
    @PrimaryKey(autoGenerate = true) val id: Long = 0, val inputText: String,
    val inputType: String = "voice", val selectedTool: String = "", val toolArgsJson: String = "{}",
    val riskLevel: Int = 0, val status: String = "success", val errorMessage: String? = null,
    val sttLatencyMs: Long? = null, val modelLatencyMs: Long? = null, val ttsLatencyMs: Long? = null,
    val createdAt: Long = 1,
)
@Entity(tableName = "model_metadata")
data class SevenModelMetadata(
    @PrimaryKey(autoGenerate = true) val id: Long = 0, val modelName: String,
    val modelType: String, val localPath: String, val checksum: String = "",
    val status: String = "missing", val lastLoadedAt: Long? = null,
)
// v7 conversation_turns: NOT a thread column yet — the migration must add it.
// vaultRevision dates from MIGRATION_4_5 (column created with DEFAULT 1), so v7 already has it.
@Entity(tableName = "conversation_turns", indices = [Index("sessionId"), Index("vaultRecordId")])
data class SevenTurn(
    @PrimaryKey(autoGenerate = true) val id: Long = 0, val sessionId: String, val role: String,
    val content: String, val inputType: String, val createdAt: Long = 1,
    val vaultRecordId: String? = null,
    @androidx.room.ColumnInfo(defaultValue = "1") val vaultRevision: Int = 1,
)
@Dao interface SevenDao {
    @Query("SELECT * FROM conversation_turns ORDER BY id") fun turns(): List<SevenTurn>
    @Insert fun turn(t: SevenTurn): Long
    @Insert fun note(n: SevenNote): Long
}
@Database(
    entities = [
        SevenNote::class, SevenSkill::class, SevenMemory::class, SevenActionLog::class,
        SevenModelMetadata::class, PendingTombstoneEntity::class, PendingWriteEntity::class,
        SevenTurn::class,
    ],
    version = 7,
    exportSchema = false,
)
abstract class SevenDatabase : RoomDatabase() { abstract fun fixture(): SevenDao }

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class ConversationThreadMigrationTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun v8Database(name: String): UnoOneDatabase =
        Room.databaseBuilder(context, UnoOneDatabase::class.java, name)
            .allowMainThreadQueries()
            .build()

    @After
    fun cleanUp() {
        for (name in listOf("threads-migration-legacy.db", "threads-migration-fresh.db")) {
            context.deleteDatabase(name)
        }
    }

    @Test
    fun turnsRetainValuesAndEveryLegacySessionBecomesAThread() = runBlocking {
        val name = "threads-migration-legacy.db"
        // Real Room v7 database (frozen shapes), two turns with a user first.
        val seven = Room.databaseBuilder(context, SevenDatabase::class.java, name)
            .allowMainThreadQueries().build()
        val dao = seven.fixture()
        dao.turn(SevenTurn(sessionId = "legacy-session-a", role = "user",
            content = "create note legacy proof", inputType = "text", createdAt = 100))
        dao.turn(SevenTurn(sessionId = "legacy-session-a", role = "assistant",
            content = "Done. Note saved.", inputType = "text", createdAt = 200))
        seven.close()

        val v8 = v8Database(name)
        val turnDao = v8.conversationTurnDao()

        // Opening the real DB on this v7 file runs the full 7→8→9 chain; Room's own schema
        // validation passes at open, and the header version is the live one.
        assertEquals(UnoOneDatabase.SCHEMA_HEAD, v8.openHelper.writableDatabase.version)
        // The v9 agent-task lane works on migrated data too.
        assertTrue(v8.agentTaskDao().dueTasks(now = 10, limit = 10).isEmpty())
        // Retained values; the backfill points every legacy row at its own session thread.
        val turns = turnDao.allOnce()
        assertEquals(2, turns.size)
        assertTrue(turns.all { it.threadId == "legacy-session-a" })
        assertEquals("create note legacy proof", turns.first { it.role == "user" }.content)

        // The legacy session became a real drawer row, titled by the first user turn.
        val thread = turnDao.getThread("legacy-session-a")
        assertNotNull("migration must create a thread row per legacy session", thread)
        assertEquals("create note legacy proof", thread!!.title)
        assertEquals(100, thread.createdAt)
        assertEquals(200, thread.lastActiveAt)
        assertFalse(thread.archived)

        // Thread reads work on migrated data.
        val turnsOfThread = turnDao.observeThreadTurns("legacy-session-a").first()
        assertEquals(2, turnsOfThread.size)
        val recent = turnDao.recentTurns("legacy-session-a", 1)
        assertEquals(1, recent.size)
        assertEquals("Done. Note saved.", recent.first().content) // newest first
        v8.close()
    }

    @Test
    fun freshV8CreateAlsoWorksWithoutMigration() = runBlocking {
        val name = "threads-migration-fresh.db"
        context.deleteDatabase(name)
        val v8 = v8Database(name)
        try {
            val dao = v8.conversationTurnDao()
            dao.ensureThread("fresh-thread", "hello there friend", 10)
            dao.insert(
                com.unoone.agent.storage.entity.ConversationTurnEntity(
                    sessionId = "fresh-session", threadId = "fresh-thread",
                    role = "user", content = "hello", inputType = "text", createdAt = 10,
                ),
            )
            val rows = dao.observeThreadTurns("fresh-thread").first()
            assertEquals("hello", rows.single().content)
        } finally { v8.close() }
        assertEquals(File(context.getDatabasePath(name).absolutePath).exists(), true)
    }
}