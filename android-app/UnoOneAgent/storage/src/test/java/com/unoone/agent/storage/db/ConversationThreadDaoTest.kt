package com.unoone.agent.storage.db

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.unoone.agent.storage.entity.ConversationTurnEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Pins the conversation-thread semantics of the chat UI's history drawer:
 * a thread is created once, its first-turn title never rewritten, lastActive
 * ordering drives the drawer, and archiving hides a thread without deleting
 * a single turn (archive-only this round; deletes keep the synced-only guard).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ConversationThreadDaoTest {

    private lateinit var db: UnoOneDatabase

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            UnoOneDatabase::class.java,
        ).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() { db.close() }

    private fun turn(threadId: String, role: String, content: String, createdAt: Long) =
        ConversationTurnEntity(
            sessionId = "session-$createdAt",
            threadId = threadId,
            role = role,
            content = content,
            inputType = "text",
            createdAt = createdAt,
        )

    @Test
    fun ensureThreadCreatesOnceAndNeverRewritesTheTitle() = runBlocking {
        val dao = db.conversationTurnDao()
        dao.ensureThread("t1", "note about spices", now = 100)
        dao.ensureThread("t1", "a totally different title", now = 200)
        assertEquals("note about spices", dao.getThread("t1")!!.title)
    }

    @Test
    fun touchThreadBumpsLastActiveAndOrdersTheDrawer() = runBlocking {
        val dao = db.conversationTurnDao()
        dao.ensureThread("old", "older chat", now = 100)
        dao.ensureThread("new", "newer chat", now = 300)
        dao.touchThread("old", lastActiveAt = 500)
        val drawer = dao.observeThreads().first()
        assertEquals(listOf("old", "new"), drawer.map { it.id })
    }

    @Test
    fun observeThreadTurnsReturnsSpokenOrderAndRecentTurnsReturnsNewestFirst() = runBlocking {
        val dao = db.conversationTurnDao()
        dao.ensureThread("t1", "first question", now = 10)
        dao.insert(turn("t1", "user", "first question", 10))
        dao.insert(turn("t1", "assistant", "first answer", 20))
        dao.insert(turn("t1", "user", "second question", 30))

        val spoken = dao.observeThreadTurns("t1").first()
        assertEquals(listOf(10L, 20L, 30L), spoken.map { it.createdAt })

        val newestFirst = dao.recentTurns("t1", 2)
        assertEquals(listOf(30L, 20L), newestFirst.map { it.createdAt })
        assertEquals(2, newestFirst.size)
    }

    @Test
    fun archiveThreadHidesFromDrawerButKeepsEveryTurn() = runBlocking {
        val dao = db.conversationTurnDao()
        dao.ensureThread("t1", "archived chat", now = 10)
        dao.ensureThread("t2", "live chat", now = 20)
        dao.insert(turn("t1", "user", "archived chat", 10))

        assertEquals(1, dao.archiveThread("t1"))

        val drawer = dao.observeThreads().first()
        assertEquals(listOf("t2"), drawer.map { it.id })
        // Nothing deleted: the turns and the row remain.
        assertEquals(1, dao.observeThreadTurns("t1").first().size)
        assertEquals(true, dao.getThread("t1")!!.archived)
    }

    @Test
    fun threadTurnQueriesIgnoreOtherThreadsAndOldDeletionGuardsStillWork() = runBlocking {
        val dao = db.conversationTurnDao()
        dao.ensureThread("a", "chat a", now = 10)
        dao.ensureThread("b", "chat b", now = 20)
        dao.insert(turn("a", "user", "a's turn", 10))
        dao.insert(turn("b", "user", "b's turn", 20))
        assertEquals(listOf("a's turn"), dao.observeThreadTurns("a").first().map { it.content })
        assertEquals(listOf("b's turn"), dao.recentTurns("b", 5).map { it.content })

        // Synced-only deletion guard is untouched by the thread columns.
        val deleted = dao.deleteSynced()
        assertEquals(0, deleted) // nothing is synced yet (no vault link) — nothing may be lost
        assertTrue(dao.allOnce().all { it.vaultRecordId == null })
    }
}