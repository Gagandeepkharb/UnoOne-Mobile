package com.unoone.agent.storage.db

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.unoone.agent.storage.entity.MemoryEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Real Room-generated DAO over SQLite, not mocked getByTypeList / candidate lists. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MemoryContextDaoTest {
    private lateinit var db: UnoOneDatabase

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), UnoOneDatabase::class.java)
            .allowMainThreadQueries().build()
    }
    @After fun tearDown() = db.close()

    @Test fun `each supported type is hard capped with deterministic recency and no writes`() = runBlocking {
        val dao = db.memoryDao()
        for (type in listOf("preference", "correction", "pattern", "outcome", "envobs")) {
            val ids = (1..40).map { n -> dao.insert(MemoryEntity(key = "$type-$n", value = "value-$n",
                type = type, updatedAt = 7, vaultRecordId = "vault-$n", vaultRevision = 3)) }
            val before = dao.getByTypeList(type).sortedBy { it.id }
            val rows = dao.getContextCandidates(type)
            assertEquals(32, rows.size)
            assertEquals(ids.reversed().take(32), rows.map { it.id })
            assertEquals(before, dao.getByTypeList(type).sortedBy { it.id })
        }
        dao.insert(MemoryEntity(key = "hypo", value = "must not surface", type = "envobs_hypo"))
        assertTrue(dao.getContextCandidates("envobs_hypo").isEmpty())
    }

    @Test fun `byte guards return null payloads not prefixes including Unicode and embedded NUL`() = runBlocking {
        val dao = db.memoryDao()
        val values = listOf("x".repeat(4096), "x".repeat(4097), "😀".repeat(1024),
            "😀".repeat(1025), "ok\u0000" + "x".repeat(5000), "x".repeat(1_000_000))
        val ids = values.mapIndexed { n, value -> dao.insert(MemoryEntity(key = "key-$n", value = value, type = "envobs")) }
        val rows = dao.getContextCandidates("envobs").associateBy { it.id }
        for (n in values.indices) {
            val row = rows.getValue(ids[n])
            if (n == 0 || n == 2) assertEquals(values[n], row.value)
            else { assertNull(row.value); assertNull(row.key) }
            assertEquals("read must leave original bytes intact", values[n], dao.getByIdOnce(ids[n])!!.value)
        }
        val longKey = "😀".repeat(129) // 516 UTF-8 bytes, only 258 UTF-16 units
        val id = dao.insert(MemoryEntity(key = longKey, value = "small", type = "preference"))
        val row = dao.getContextCandidates("preference").single()
        assertNull(row.key)
        assertNull(row.value)
        assertEquals(longKey, dao.getByIdOnce(id)!!.key)
    }
}
