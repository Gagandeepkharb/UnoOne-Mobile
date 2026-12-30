package com.unoone.agent.storage.db

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.unoone.agent.storage.entity.LocalReminderEntity
import com.unoone.agent.storage.entity.NotificationEventEntity
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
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
class LocalReminderDaoTest {
    private lateinit var db: UnoOneDatabase
    @Before fun setUp() { db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), UnoOneDatabase::class.java).allowMainThreadQueries().build() }
    @After fun tearDown() { db.close() }
    private fun row() = LocalReminderEntity("test", "display only", 100, "UTC", "2026-05-01", "09:00", "NONE", createdAt = 1, updatedAt = 1)

    @Test fun `concurrent claims have exactly one winner`() = runBlocking {
        val dao = db.localReminderDao(); dao.insert(row())
        val winners = coroutineScope { (1..8).map { async { dao.claim("test", 1, 100) } }.map { it.await() }.sum() }
        assertEquals(1, winners)
        assertTrue(dao.due(101, 32).isEmpty())
    }

    @Test fun `durable claim is not selected after interruption and is never automatically replayed`() = runBlocking {
        val dao = db.localReminderDao(); dao.insert(row())
        assertEquals(1, dao.claim("test", 1, 100))
        assertTrue(dao.due(100000, 32).isEmpty())
        assertEquals(1, dao.markInterrupted(101, 100000))
        assertEquals("UNKNOWN", dao.get("test")!!.state)
        assertTrue(dao.due(100000, 32).isEmpty())
        dao.resumeBlocked(100001)
        assertEquals("UNKNOWN", dao.get("test")!!.state)
    }

    @Test fun `edit and cancel fence stale worker receipts`() = runBlocking {
        val dao = db.localReminderDao(); dao.insert(row()); dao.claim("test", 1, 100)
        assertEquals(1, dao.edit("test", 1, "edited", 200, "UTC", "2026-05-02", "09:00", "DAILY", 101))
        assertEquals(0, dao.finishClaim("test", 1, "NOTIFIED", 100, 102, 102, "stale"))
        assertEquals(1, dao.decide("test", 2, "CANCELLED", 200, 103, null, "cancelled"))
        assertEquals(0, dao.claim("test", 2, 300))
        assertTrue(dao.due(300, 32).isEmpty())
    }

    @Test fun `notification submission does not mark user completion`() = runBlocking {
        val dao = db.localReminderDao(); dao.insert(row()); dao.claim("test", 1, 100)
        dao.finishClaim("test", 1, "NOTIFIED", 100, 100, 100, "submitted; visibility unknown")
        assertNull(dao.get("test")!!.completedAt)
        assertEquals(100L, dao.get("test")!!.notifiedAt)
    }

    @Test fun `blocked permission requires explicit resume`() = runBlocking {
        val dao = db.localReminderDao(); dao.insert(row()); dao.claim("test", 1, 100)
        dao.finishClaim("test", 1, "BLOCKED", 100, 100, null, "permission denied")
        assertTrue(dao.due(200, 32).isEmpty())
        assertEquals(1, dao.resumeBlocked(201))
        assertEquals(1, dao.due(201, 32).size)
    }

    @Test fun `snooze reschedules only selected row and delete removes it`() = runBlocking {
        val dao = db.localReminderDao(); dao.insert(row())
        dao.decide("test", 1, "READY", 500, 101, null, "user snoozed")
        assertTrue(dao.due(499, 32).isEmpty())
        assertEquals(1, dao.due(500, 32).size)
        assertEquals("09:00", dao.get("test")!!.localTime)
        assertEquals(1, dao.delete("test", 2))
        assertNull(dao.get("test"))
    }

    @Test fun `migration creates usable reminder table without rewriting old notification rows`() = runBlocking {
        // Additive SQL smoke test, NOT a replacement for exported-schema MigrationTestHelper.
        val event = NotificationEventEntity(packageName = "source", title = "retained", text = "x", postedAt = 1, receivedAt = 2)
        db.notificationEventDao().insert(event)
        val sql = db.openHelper.writableDatabase
        sql.execSQL("DROP TABLE local_reminders")
        UnoOneDatabase.MIGRATION_9_10.migrate(sql)
        db.localReminderDao().insert(row())
        assertEquals("display only", db.localReminderDao().get("test")!!.title)
        assertEquals("retained", db.notificationEventDao().recent(1).single().title)
        assertEquals(12, UnoOneDatabase.SCHEMA_HEAD)
    }
}
