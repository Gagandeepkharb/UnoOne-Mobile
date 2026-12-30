package com.unoone.agent.storage.db

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.unoone.agent.storage.entity.AssistantMessageEntity
import com.unoone.agent.storage.entity.AssistantRunTrailEntity
import com.unoone.agent.storage.entity.AssistantRuntimeEntity
import com.unoone.agent.storage.entity.NotificationEventEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AssistantStoresDaoTest {
    private lateinit var db: UnoOneDatabase
    @Before fun setUp() { db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), UnoOneDatabase::class.java).allowMainThreadQueries().build() }
    @After fun tearDown() { db.close() }

    private fun message(id: String, sourceEventId: Long, sender: String = "Amma", postedAt: Long = 1) =
        AssistantMessageEntity(id = id, channel = "whatsapp", sender = sender, text = "hi", postedAt = postedAt, seenAt = 2, sourceEventId = sourceEventId)

    private fun trail(id: String, startedAt: Long) = AssistantRunTrailEntity(
        id = id, kind = "scheduled", instruction = "remind me", status = "VERIFIED",
        receipt = "done: ok", startedAt = startedAt, endedAt = startedAt + 10)

    @Test fun `assistant messages dedupe by sourceEventId so a sweep rerun inserts nothing`() = runBlocking {
        val dao = db.assistantMessageDao()
        assertEquals(1, dao.insertAll(listOf(message("m1", 9))).count { it != -1L })
        // DIFFERENT primary key, SAME sourceEventId → IGNOREd by the unique index.
        assertEquals(0, dao.insertAll(listOf(message("m1-again", 9))).count { it != -1L })
        // Same PK again → also IGNOREd.
        assertEquals(0, dao.insertAll(listOf(message("m1", 9))).count { it != -1L })
        assertEquals(1, dao.count())
        assertEquals(2, dao.insertAll(listOf(message("m2", 10), message("m3", 11))).count { it != -1L })
        assertEquals(3, dao.count())
    }

    @Test fun `assistant message retention keeps only the newest rows`() = runBlocking {
        val dao = db.assistantMessageDao()
        dao.insertAll((1..10).map { message("m$it", it.toLong(), postedAt = it.toLong()) })
        // retainNewest returns the number of rows DELETED (10 − 2).
        assertEquals(8, dao.retainNewest(2))
        assertEquals(2, dao.count())
        // Newest by postedAt survive.
        assertEquals(listOf("m10", "m9"), dao.recent(5).map { it.id })
    }

    @Test fun `channel filter returns only whatsapp rows newest first`() = runBlocking {
        val dao = db.assistantMessageDao()
        dao.insertAll(listOf(
            message("m1", 1, postedAt = 3), message("m2", 2, postedAt = 9),
            message("m3", 3, postedAt = 6).copy(channel = "email"),
        ))
        assertEquals(listOf("m2", "m1"), dao.recentForChannel("whatsapp", 10).map { it.id })
        assertEquals(2, dao.recentForChannel("whatsapp", 10).size)
        assertEquals(3, dao.count()) // count() is unfiltered — the email row exists too
    }

    @Test fun `run trails insert recall and retention bound`() = runBlocking {
        val dao = db.assistantRunTrailDao()
        (1..6).forEach { dao.insert(trail("t$it", startedAt = it.toLong())) }
        assertEquals(6, dao.count())
        assertEquals(listOf("t6", "t5", "t4"), dao.recent(3).map { it.id })
        assertEquals(1, dao.retainNewest(5))
        assertEquals(5, dao.count())
        assertFalse(dao.recent(10).any { it.id == "t1" })
    }

    @Test fun `runtime is a single REPLACE-upserted row`() = runBlocking {
        val dao = db.assistantRuntimeDao()
        assertNull(dao.get())
        dao.upsert(AssistantRuntimeEntity(id = "runtime", waCursor = 5, prefsJson = "{}", digestStateJson = "{}"))
        assertEquals(5L, dao.get()!!.waCursor)
        // Second upsert replaces, never duplicates (fixed single-row contract).
        dao.upsert(AssistantRuntimeEntity(id = "runtime", waCursor = 9, prefsJson = "{}", digestStateJson = "{}", sweeps = 2, lastNote = "ok"))
        assertEquals(9L, dao.get()!!.waCursor)
        assertEquals(2L, dao.get()!!.sweeps)
        assertEquals(1, dao.deleteAll())
        assertNull(dao.get())
    }

    @Test fun `notification afterId consumes strictly past the cursor in ascending order`() = runBlocking {
        val dao = db.notificationEventDao()
        insertEvent(dao, "com.whatsapp"); insertEvent(dao, "com.other"); insertEvent(dao, "com.whatsapp.w4b")
        val cursor = 1L // first event already consumed
        val next = dao.afterId(cursor, listOf("com.whatsapp", "com.whatsapp.w4b"), 36)
        assertEquals(1, next.size)
        assertTrue(next.single().packageName in setOf("com.whatsapp", "com.whatsapp.w4b"))
        assertTrue(next.single().id > cursor)
        // Cap keeps bursts pending; maxId tracks the highest event id regardless of package.
        assertEquals(1, dao.afterId(cursor, listOf("com.whatsapp", "com.whatsapp.w4b"), 1).size)
        assertEquals(3L, dao.maxId())
        assertTrue(dao.afterId(3L, listOf("com.whatsapp"), 36).isEmpty())
        assertEquals(2, dao.afterId(0L, listOf("com.whatsapp", "com.whatsapp.w4b"), 36).size)
    }

    private suspend fun insertEvent(dao: com.unoone.agent.storage.dao.NotificationEventDao, pkg: String): Long =
        dao.insert(NotificationEventEntity(packageName = pkg, title = "t", text = "x", postedAt = 1, receivedAt = 1))

    @Test fun `migration 11_12 adds assistant tables without touching prior rows`() = runBlocking {
        // Additive SQL smoke test, NOT a replacement for exported-schema MigrationTestHelper.
        val event = NotificationEventEntity(packageName = "source", title = "retained", text = "x", postedAt = 1, receivedAt = 2)
        db.notificationEventDao().insert(event)
        val sql = db.openHelper.writableDatabase
        sql.execSQL("DROP TABLE assistant_messages")
        sql.execSQL("DROP TABLE assistant_run_trails")
        sql.execSQL("DROP TABLE assistant_runtime")
        UnoOneDatabase.MIGRATION_11_12.migrate(sql)
        // New lanes are usable again immediately.
        db.assistantRuntimeDao().upsert(AssistantRuntimeEntity(id = "runtime", waCursor = 3, prefsJson = "{}", digestStateJson = "{}"))
        assertEquals(3L, db.assistantRuntimeDao().get()!!.waCursor)
        db.assistantMessageDao().insertAll(listOf(message("m1", 1)))
        assertEquals(1, db.assistantMessageDao().count())
        db.assistantRunTrailDao().insert(trail("t1", 1))
        assertEquals(1, db.assistantRunTrailDao().count())
        // Prior rows survive untouched.
        assertEquals("retained", db.notificationEventDao().recent(1).single().title)
        assertEquals(12, UnoOneDatabase.SCHEMA_HEAD)
    }
}