package com.unoone.agent.storage.db

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.unoone.agent.storage.entity.NotificationEventEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Pins the read-only notification intake store: ordering, bounded retention, clean clear. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NotificationEventDaoTest {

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

    @Test
    fun `recent returns newest first and retention keeps only the newest rows`() = runBlocking {
        val dao = db.notificationEventDao()
        for (i in 1..210) {
            dao.insert(NotificationEventEntity(
                packageName = "com.pkg$i", title = "t$i", text = "hello $i",
                postedAt = i.toLong(), receivedAt = i.toLong()))
        }
        val recent = dao.recent(5)
        assertEquals(210L, recent.first().postedAt)
        assertEquals(206L, recent.last().postedAt)
        assertEquals("retention deletes exactly the 10 rows beyond the newest 200", 10, dao.retainNewest(200))
        assertEquals(200, dao.count())
        assertEquals("the oldest rows were the ones dropped", 11L, dao.recent(200).last().postedAt)
    }

    @Test
    fun `deleteAll clears intake completely`() = runBlocking {
        val dao = db.notificationEventDao()
        dao.insert(NotificationEventEntity(packageName = "p", title = "t", text = "x",
            postedAt = 1, receivedAt = 1))
        assertEquals(1, dao.deleteAll())
        assertEquals(0, dao.count())
    }
}