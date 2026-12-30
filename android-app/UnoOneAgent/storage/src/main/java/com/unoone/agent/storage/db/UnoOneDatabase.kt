package com.unoone.agent.storage.db

import com.unoone.agent.storage.dao.LocalReminderDao
import com.unoone.agent.storage.entity.LocalReminderEntity
import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.unoone.agent.storage.dao.ActionLogDao
import com.unoone.agent.storage.dao.AgentTaskDao
import com.unoone.agent.storage.dao.AssistantMessageDao
import com.unoone.agent.storage.dao.AssistantRunTrailDao
import com.unoone.agent.storage.dao.AssistantRuntimeDao
import com.unoone.agent.storage.dao.NotificationEventDao
import com.unoone.agent.storage.dao.ConversationTurnDao
import com.unoone.agent.storage.dao.MemoryDao
import com.unoone.agent.storage.dao.ModelMetadataDao
import com.unoone.agent.storage.dao.NoteDao
import com.unoone.agent.storage.dao.PendingTombstoneDao
import com.unoone.agent.storage.dao.PendingWriteDao
import com.unoone.agent.storage.dao.SkillDao
import com.unoone.agent.storage.entity.ActionLogEntity
import com.unoone.agent.storage.entity.ConversationThreadEntity
import com.unoone.agent.storage.entity.ConversationTurnEntity
import com.unoone.agent.storage.entity.ScheduledTaskEntity
import com.unoone.agent.storage.entity.NotificationEventEntity
import com.unoone.agent.storage.entity.MemoryEntity
import com.unoone.agent.storage.entity.ModelMetadataEntity
import com.unoone.agent.storage.entity.NoteEntity
import com.unoone.agent.storage.entity.PendingTombstoneEntity
import com.unoone.agent.storage.entity.PendingWriteEntity
import com.unoone.agent.storage.entity.SkillEntity

@Database(
    entities = [
        NoteEntity::class,
        SkillEntity::class,
        MemoryEntity::class,
        ActionLogEntity::class,
        ModelMetadataEntity::class,
        PendingTombstoneEntity::class,
        PendingWriteEntity::class,
        ConversationThreadEntity::class,
        ConversationTurnEntity::class,
        ScheduledTaskEntity::class,
        NotificationEventEntity::class,
        LocalReminderEntity::class,
        com.unoone.agent.storage.entity.ConversationWorkflowEntity::class,
        com.unoone.agent.storage.entity.WorkflowStepLinkEntity::class,
        com.unoone.agent.storage.entity.CalendarOperationEntity::class,
        com.unoone.agent.storage.entity.AssistantMessageEntity::class,
        com.unoone.agent.storage.entity.AssistantRunTrailEntity::class,
        com.unoone.agent.storage.entity.AssistantRuntimeEntity::class
    ],
    version = 12,
    exportSchema = true
)
abstract class UnoOneDatabase : RoomDatabase() {
    /** Install on EVERY builder (production, encrypted conversion, tests), not opt-in DI wiring.
     * Room 2.8 configuration copy preserves factory, executors, recovery and migration policy.
     */
    @Suppress("RestrictedApi")
    override fun init(configuration: androidx.room.DatabaseConfiguration) {
        configuration.migrationContainer.addMigrations(MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12)
        super.init(configuration.copy(callbacks = configuration.callbacks.orEmpty() + OUTBOX_CALLBACK))
    }

    abstract fun noteDao(): NoteDao
    abstract fun skillDao(): SkillDao
    abstract fun memoryDao(): MemoryDao
    abstract fun actionLogDao(): ActionLogDao
    abstract fun modelMetadataDao(): ModelMetadataDao
    abstract fun pendingTombstoneDao(): PendingTombstoneDao
    abstract fun pendingWriteDao(): PendingWriteDao

    /** See [VaultOutboxSchema.restartForNewVault]: used only when the old vault can never be opened again. */
    fun restartVaultOutbox() = VaultOutboxSchema.restartForNewVault(openHelper.writableDatabase)
    abstract fun conversationTurnDao(): ConversationTurnDao
    abstract fun agentTaskDao(): AgentTaskDao
    abstract fun notificationEventDao(): NotificationEventDao
    abstract fun localReminderDao(): LocalReminderDao

    abstract fun conversationWorkflowDao(): com.unoone.agent.storage.dao.ConversationWorkflowDao

    abstract fun calendarOperationDao(): com.unoone.agent.storage.dao.CalendarOperationDao

    abstract fun assistantMessageDao(): AssistantMessageDao

    abstract fun assistantRunTrailDao(): AssistantRunTrailDao

    abstract fun assistantRuntimeDao(): AssistantRuntimeDao

    companion object {
        /** The shipped schema head, referenced by every schema-acceptance gate
         * (e.g. RecoveryOpenHelperFactory's admission range) so a future migration cannot
         * leave an acceptance gate stale again. Must equal the @Database version literal —
         * SchemaHeadConsistencyTest pins that equality (2026-10-18 phone round: gate said
         * `1..7` while the head was 9 — fresh DB re-open refused).
         */
        const val SCHEMA_HEAD: Int = 12
        private val OUTBOX_CALLBACK = object : RoomDatabase.Callback() {
            override fun onCreate(db: SupportSQLiteDatabase) { VaultOutboxSchema.install(db) }
            override fun onOpen(db: SupportSQLiteDatabase) { VaultOutboxSchema.install(db) }
        }

        /**
         * v11 → v12: the assistant lane stores. Three additive tables, nothing rewritten,
         * same discipline as 8→9 (device-local, no vault mirror this generation):
         * assistant_messages (WhatsApp-derived inbound messages from the read-only
         * notification intake, idempotent by sourceEventId), assistant_run_trails (one honest
         * receipt row per run — the "remember all activities" store), assistant_runtime
         * (single-row sweep cursors/prefs/alert bookkeeping). A wiped database ends the
         * stores; they re-arm from live events, never silently.
         */
        val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS assistant_messages (" +
                        "id TEXT NOT NULL, " +
                        "channel TEXT NOT NULL, " +
                        "sender TEXT NOT NULL, " +
                        "text TEXT NOT NULL, " +
                        "postedAt INTEGER NOT NULL, " +
                        "seenAt INTEGER NOT NULL, " +
                        "sourceEventId INTEGER NOT NULL, " +
                        "PRIMARY KEY(id))"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_assistant_messages_postedAt ON assistant_messages (postedAt)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_assistant_messages_channel ON assistant_messages (channel)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_assistant_messages_sourceEventId ON assistant_messages (sourceEventId)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS assistant_run_trails (" +
                        "id TEXT NOT NULL, " +
                        "kind TEXT NOT NULL, " +
                        "instruction TEXT NOT NULL, " +
                        "status TEXT NOT NULL, " +
                        "receipt TEXT NOT NULL, " +
                        "startedAt INTEGER NOT NULL, " +
                        "endedAt INTEGER NOT NULL, " +
                        "PRIMARY KEY(id))"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_assistant_run_trails_startedAt ON assistant_run_trails (startedAt)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS assistant_runtime (" +
                        "id TEXT NOT NULL, " +
                        "waCursor INTEGER NOT NULL, " +
                        "prefsJson TEXT NOT NULL, " +
                        "digestStateJson TEXT NOT NULL, " +
                        "lastSweepAt INTEGER NOT NULL, " +
                        "sweeps INTEGER NOT NULL, " +
                        "lastNote TEXT NOT NULL, " +
                        "PRIMARY KEY(id))"
                )
            }
        }

        /** Local UI checkpoints/receipt correlations only; deliberately outside vault outbox. */
        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS calendar_operations (operationId TEXT NOT NULL, workflowId TEXT NOT NULL, threadId TEXT NOT NULL, reviewDigest TEXT NOT NULL, state TEXT NOT NULL, eventUri TEXT, expectedJson TEXT NOT NULL, createdAt INTEGER NOT NULL, PRIMARY KEY(operationId))")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_calendar_operations_workflowId ON calendar_operations (workflowId)")
                db.execSQL("CREATE TABLE IF NOT EXISTS conversation_workflows (id TEXT NOT NULL, threadId TEXT NOT NULL, kind TEXT NOT NULL, revision INTEGER NOT NULL, checkpoint TEXT NOT NULL, taskId TEXT NOT NULL, sourceDigest TEXT NOT NULL, updatedAt INTEGER NOT NULL, PRIMARY KEY(id))")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_conversation_workflows_threadId ON conversation_workflows (threadId)")
                db.execSQL("CREATE TABLE IF NOT EXISTS workflow_step_links (workflowId TEXT NOT NULL, stepId TEXT NOT NULL, kind TEXT NOT NULL, receiptId TEXT NOT NULL, status TEXT NOT NULL, reviewDigest TEXT NOT NULL, observedAt INTEGER NOT NULL, PRIMARY KEY(workflowId, stepId), FOREIGN KEY(workflowId) REFERENCES conversation_workflows(id) ON UPDATE NO ACTION ON DELETE NO ACTION)")
            }
        }

        /** Additive local display-only reminders, on the same encrypted connection. */
        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS local_reminders (" +
                    "id TEXT NOT NULL, title TEXT NOT NULL, dueAt INTEGER NOT NULL, " +
                    "zoneId TEXT NOT NULL, anchorDate TEXT NOT NULL, localTime TEXT NOT NULL, " +
                    "recurrence TEXT NOT NULL, state TEXT NOT NULL, revision INTEGER NOT NULL, " +
                    "createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL, claimedAt INTEGER, " +
                    "notifiedAt INTEGER, completedAt INTEGER, outcome TEXT NOT NULL, PRIMARY KEY(id))")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_local_reminders_state_dueAt ON local_reminders (state, dueAt)")
            }
        }

        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE notes ADD COLUMN vaultRevision INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE pending_writes ADD COLUMN revision INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE pending_writes ADD COLUMN origin TEXT NOT NULL DEFAULT 'HISTORICAL'")
                db.execSQL("ALTER TABLE pending_tombstones ADD COLUMN revision INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE pending_tombstones ADD COLUMN origin TEXT NOT NULL DEFAULT 'HISTORICAL'")
                // Old pending IDs may name records written before a crash. Never call them fresh.
                db.execSQL("UPDATE pending_writes SET revision = CASE recordKind WHEN 'MEMORY' THEN COALESCE((SELECT vaultRevision + 1 FROM memories WHERE id = localId),1) WHEN 'ENVOBS' THEN COALESCE((SELECT vaultRevision + 1 FROM memories WHERE id = localId),1) WHEN 'SKILL' THEN COALESCE((SELECT vaultRevision + 1 FROM skills WHERE id = localId),1) ELSE 1 END")
                VaultOutboxSchema.install(db)
                VaultOutboxSchema.seedUnlinked(db)
            }
        }

        /**
         * v7 → v8: conversation threads for the chat UI. A new thread table
         * (drawer groups) plus a threadId column on turns; legacy rows — and
         * every turn hydrated from vault records authored before threads
         * existed — are backfilled to their own one-command thread, so no
         * history is orphaned or lost. Non-destructive: nothing is deleted
         * or rewritten beyond that backfill.
         */
        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS conversation_threads (" +
                        "id TEXT NOT NULL, " +
                        "title TEXT NOT NULL, " +
                        "createdAt INTEGER NOT NULL, " +
                        "lastActiveAt INTEGER NOT NULL, " +
                        "archived INTEGER NOT NULL DEFAULT 0, " +
                        "PRIMARY KEY(id))"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_conversation_threads_lastActiveAt ON conversation_threads (lastActiveAt)")
                db.execSQL("ALTER TABLE conversation_turns ADD COLUMN threadId TEXT NOT NULL DEFAULT ''")
                db.execSQL("UPDATE conversation_turns SET threadId = sessionId WHERE threadId = ''")
                // Each legacy session becomes ONE thread row, titled by its
                // first user turn, so migrated history appears in the drawer.
                db.execSQL(
                    "INSERT INTO conversation_threads (id, title, createdAt, lastActiveAt, archived) " +
                        "SELECT t.sessionId, " +
                        "COALESCE((SELECT t2.content FROM conversation_turns t2 " +
                        "WHERE t2.sessionId = t.sessionId AND t2.role = 'user' " +
                        "ORDER BY t2.createdAt ASC, t2.id ASC LIMIT 1), ''), " +
                        "MIN(t.createdAt), MAX(t.createdAt), 0 " +
                        "FROM conversation_turns t GROUP BY t.sessionId"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_conversation_turns_threadId ON conversation_turns (threadId)")
            }
        }

        /**
         * v8 → v9: background-agent stores. Two additive tables, nothing rewritten:
         * scheduled_tasks (user-authored commands the agent runs in the background, with
         * verification receipts) and notification_events (user-granted read-only intake).
         * No vault mirror for either this generation — a wiped database ends both stores,
         * which are re-armed/re-granted explicitly, never silently.
         */
        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS scheduled_tasks (" +
                        "id TEXT NOT NULL, " +
                        "title TEXT NOT NULL, " +
                        "instruction TEXT NOT NULL, " +
                        "nextRunAt INTEGER NOT NULL, " +
                        "intervalMillis INTEGER NOT NULL DEFAULT 0, " +
                        "enabled INTEGER NOT NULL DEFAULT 1, " +
                        "createdAt INTEGER NOT NULL, " +
                        "lastRunAt INTEGER, " +
                        "lastRunStatus TEXT, " +
                        "lastReceipt TEXT, " +
                        "PRIMARY KEY(id))"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_scheduled_tasks_nextRunAt ON scheduled_tasks (nextRunAt)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS notification_events (" +
                        "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "packageName TEXT NOT NULL, " +
                        "title TEXT NOT NULL, " +
                        "text TEXT NOT NULL, " +
                        "postedAt INTEGER NOT NULL, " +
                        "receivedAt INTEGER NOT NULL)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_notification_events_postedAt ON notification_events (postedAt)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_notification_events_packageName ON notification_events (packageName)")
            }
        }

        /**
         * Migration from v1 (no indexes) to v2 (indexes on title, tags, createdAt, etc.).
         * Safe to run on existing databases — CREATE INDEX IF NOT EXISTS is idempotent.
         */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // notes table indexes
                db.execSQL("CREATE INDEX IF NOT EXISTS index_notes_title ON notes (title)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_notes_tags ON notes (tags)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_notes_createdAt ON notes (createdAt)")

                // action_logs table indexes
                db.execSQL("CREATE INDEX IF NOT EXISTS index_action_logs_status ON action_logs (status)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_action_logs_createdAt ON action_logs (createdAt)")

                // memories table indexes (unique constraint on key)
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_memories_key ON memories (key)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_memories_type ON memories (type)")

                // skills table indexes (unique constraint on name)
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_skills_name ON skills (name)")
            }
        }

        /**
         * v2 → v3: the cache learns its link to the shared vault. Adds a
         * nullable vaultRecordId to notes and memories (null = local-only,
         * pending flush) and a pending_tombstones queue for deletions made
         * while the vault was detached. Room validates structurally (column
         * name/type/nullability, PK), so the exact SQL text is not compared —
         * these statements produce the structures Room expects for the new
         * schema. Adding a nullable column with no default and creating a new
         * table are non-destructive; existing rows are preserved.
         */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE notes ADD COLUMN vaultRecordId TEXT")
                db.execSQL("ALTER TABLE memories ADD COLUMN vaultRecordId TEXT")
                db.execSQL("ALTER TABLE memories ADD COLUMN vaultRevision INTEGER NOT NULL DEFAULT 1")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS pending_tombstones (" +
                        "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "vaultRecordId TEXT NOT NULL, " +
                        "recordKind TEXT NOT NULL, " +
                        "deletedAtIso TEXT NOT NULL, " +
                        "createdAt INTEGER NOT NULL)"
                )
            }
        }

        /**
         * v3 → v4: skills learn their cache→vault link, so they mirror to the
         * shared drive as DOCUMENT {kind:"skill"} records exactly like notes
         * and memories, and vault-authored skills can hydrate back. Adding
         * nullable + defaulted columns is non-destructive; existing rows are
         * preserved (they read as local-only, pending first flush).
         */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE skills ADD COLUMN vaultRecordId TEXT")
                db.execSQL("ALTER TABLE skills ADD COLUMN vaultRevision INTEGER NOT NULL DEFAULT 1")
            }
        }

        /**
         * v4 → v5: the conversation store. Every user command and every
         * spoken agent response is persisted as a turn and mirrored to the
         * shared drive as a TRANSCRIPT record, so the vault holds the whole
         * usage history from every host as ONE source. Creating a new table
         * is non-destructive; existing data is untouched.
         */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS conversation_turns (" +
                        "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "sessionId TEXT NOT NULL, " +
                        "role TEXT NOT NULL, " +
                        "content TEXT NOT NULL, " +
                        "inputType TEXT NOT NULL, " +
                        "createdAt INTEGER NOT NULL, " +
                        "vaultRecordId TEXT, " +
                        "vaultRevision INTEGER NOT NULL DEFAULT 1)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_conversation_turns_sessionId ON conversation_turns (sessionId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_conversation_turns_vaultRecordId ON conversation_turns (vaultRecordId)")
            }
        }

        /**
         * v5 → v6: interrupted-write protection. A vault record id is minted
         * and persisted BEFORE the vault write, so a retry after a crash
         * between the write and the cache-row stamp reuses the SAME record
         * id instead of duplicating the record in the vault. Creating a new
         * table is non-destructive; existing data is untouched.
         */
        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS pending_writes (" +
                        "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "recordKind TEXT NOT NULL, " +
                        "localId INTEGER NOT NULL, " +
                        "recordId TEXT NOT NULL, " +
                        "createdAt INTEGER NOT NULL)"
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_pending_writes_recordKind_localId ON pending_writes (recordKind, localId)")
            }
        }
    }
}