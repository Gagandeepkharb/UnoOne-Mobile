package com.unoone.agent.life

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.unoone.agent.core.model.BrainModelRegistry
import com.unoone.agent.core.model.BrainModelSpec
import com.unoone.agent.core.task.ModelSelectionPersistence
import com.unoone.agent.core.task.ModelSelectionState
import com.unoone.agent.memory.MemoryModule
import com.unoone.agent.storage.db.UnoOneDatabase
import com.unoone.agent.storage.entity.ConversationThreadEntity
import com.unoone.agent.storage.entity.ConversationTurnEntity
import com.unoone.agent.storage.entity.NoteEntity
import com.unoone.agent.storage.entity.ScheduledTaskEntity
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE, application = android.app.Application::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class ModelRestartContinuityTest {
    @Test fun modelChangesPreserveRecordsButDoNotResurrectForgottenFacts() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "restart-${UUID.randomUUID()}"
        val dbName = "$name.db"
        val a = BrainModelRegistry.GEMMA_4_E2B
        val b = BrainModelRegistry.GUI_OWL_1_5_4B_INSTRUCT
        val fact = "My car needs repairs at the garage"
        val other = "I enjoy piano music and violin concerts"
        val question = "what did I tell you about automobile maintenance?"
        val task = ScheduledTaskEntity("check", "Check notes", "show my notes", 5000L, createdAt = 1L)
        val claimed = task.copy(lastRunAt = 5010L, lastRunStatus = "IN_FLIGHT")
        val completed = claimed.copy(enabled = false, lastRunStatus = "RESPONDED", lastReceipt = "One note")
        val thread = ConversationThreadEntity("thread", "Trip planning", 10L, 12L)
        val user = ConversationTurnEntity(1L, "session", thread.id, "user", "Show my notes", "text", 11L)
        val reply = user.copy(id = 2L, role = "assistant", content = "One note", createdAt = 12L)
        val note = NoteEntity(1L, "Trip", "Pack a raincoat", "travel", 5L, 6L)

        fun persistence(): ModelSelectionPersistence {
            val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
            return ModelSelectionPersistence(
                read = { prefs.getString("manifest", null) },
                commit = { prefs.edit().putString("manifest", it).commit() }
            )
        }

        // Only expected values cross this boundary; rebuild the selection authority and Room each time.
        suspend fun session(expected: BrainModelSpec, next: BrainModelSpec?, body: suspend (UnoOneDatabase) -> Unit) {
            OnDeviceRecall.clear()
            val store = persistence()
            val selection = ModelSelectionState<BrainModelSpec>()
            val start = selection.resolve { requireNotNull(BrainModelRegistry.byManifestId(requireNotNull(store.current()))) }
            assertEquals(expected, start.spec)
            val db = Room.databaseBuilder(context, UnoOneDatabase::class.java, dbName)
                .allowMainThreadQueries().build()
            try {
                body(db)
                if (next != null) {
                    val changed = selection.replace(next, cancelPending = {}, checkActive = {},
                        beforePublish = { OnDeviceRecall.clear() }, persist = { store.set(it.manifestId) })
                    assertEquals(start.epoch + 1, changed.epoch)
                    assertEquals(next, selection.current()?.spec)
                    assertEquals(next.manifestId, store.current())
                }
            } finally {
                db.close()
            }
            assertTrue(context.getDatabasePath(dbName).length() > 0L)
        }

        suspend fun verify(db: UnoOneDatabase, expectedTask: ScheduledTaskEntity, format: String) {
            assertEquals(format, MemoryModule(db.memoryDao()).getPreference("format"))
            assertEquals(expectedTask, db.agentTaskDao().get(task.id))
            assertTrue(db.agentTaskDao().dueTasks(6000L, 10).isEmpty())
            assertEquals(thread, db.conversationTurnDao().getThread(thread.id))
            assertEquals(listOf(reply, user), db.conversationTurnDao().recentTurns(thread.id, 10))
            assertEquals(note, db.noteDao().getById(note.id))
        }

        suspend fun verifyRecall(memory: LivingMemoryService) {
            assertTrue(LivingMemory.recall("automobile maintenance", memory.facts(), true).isEmpty())
            val answer = requireNotNull(memory.handle(question))
            assertTrue(answer, answer.contains(fact) && !answer.contains(other))
        }

        try {
            persistence().set(a.manifestId)
            session(a, b) { db ->
                val memory = LivingMemoryService(db.memoryDao())
                assertEquals(LivingMemoryService.Kept.KEPT, memory.keep(fact, 1L))
                assertEquals(LivingMemoryService.Kept.KEPT, memory.keep(other, 2L))
                verifyRecall(memory)
                MemoryModule(db.memoryDao()).storePreference("format", "short answers")
                db.agentTaskDao().insert(task)
                assertEquals(1, db.agentTaskDao().markAttempt(task.id, 5010L))
                db.conversationTurnDao().apply {
                    ensureThread(thread.id, thread.title, thread.createdAt)
                    insert(user)
                    insert(reply)
                    touchThread(thread.id, thread.lastActiveAt)
                }
                db.noteDao().insert(note)
            }
            session(b, a) { db ->
                verify(db, claimed, "short answers")
                verifyRecall(LivingMemoryService(db.memoryDao()))
                assertEquals(1, db.agentTaskDao().completeClaim(task.id, 5010L, "RESPONDED", "One note"))
                MemoryModule(db.memoryDao()).storePreference("format", "bullet points")
            }
            var deletedId = -1L
            session(a, b) { db ->
                verify(db, completed, "bullet points")
                val memory = LivingMemoryService(db.memoryDao())
                verifyRecall(memory)
                deletedId = memory.facts().single { it.text == fact }.id
                memory.handle("forget that $fact")
                assertNull(db.memoryDao().getByIdOnce(deletedId))
            }
            session(b, null) { db ->
                verify(db, completed, "bullet points")
                assertNull(db.memoryDao().getByIdOnce(deletedId))
                val memory = LivingMemoryService(db.memoryDao())
                assertEquals(listOf(other), memory.facts().map { it.text })
                assertTrue(OnDeviceRecall.related("automobile maintenance", memory.facts()).isEmpty())
                assertEquals(LivingMemory.recallReply(emptyList(), { "" }), memory.handle(question))
            }
        } finally {
            OnDeviceRecall.clear()
            context.deleteDatabase(dbName)
            context.deleteSharedPreferences(name)
        }
    }
}
