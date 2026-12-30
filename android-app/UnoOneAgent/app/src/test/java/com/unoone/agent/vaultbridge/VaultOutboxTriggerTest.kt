package com.unoone.agent.vaultbridge

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.unoone.agent.storage.db.UnoOneDatabase
import com.unoone.agent.storage.entity.MemoryEntity
import com.unoone.agent.storage.entity.NoteEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The SQLite triggers are what make the local encrypted database authoritative: every eligible
 * write lands in `pending_writes` inside the same transaction, so a mirror failure can never lose
 * it. These tests pin the invariants the mirror relies on, against a real in-memory Room database.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VaultOutboxTriggerTest {

    private lateinit var db: UnoOneDatabase

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<android.content.Context>(), UnoOneDatabase::class.java
        ).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun `a memory write queues exactly one fresh outbox row`() = runBlocking {
        val id = db.memoryDao().insert(MemoryEntity(key = "car", value = "needs repairs", type = "general"))
        val pending = db.pendingWriteDao().get("MEMORY", id)
        assertNotNull("the trigger must enqueue the write", pending)
        assertEquals(1, pending!!.revision)
        assertEquals("FRESH", pending.origin)
        assertTrue("a record id is minted before the vault write", pending.recordId.isNotBlank())
        assertEquals(1, db.pendingWriteDao().getAll().size)
    }

    @Test
    fun `an edit keeps the same record identity and raises the revision`() = runBlocking {
        val id = db.memoryDao().insert(MemoryEntity(key = "car", value = "needs repairs", type = "general"))
        val first = db.pendingWriteDao().get("MEMORY", id)!!
        val row = db.memoryDao().getByIdOnce(id)!!
        db.memoryDao().update(row.copy(value = "needs new tyres"))
        val second = db.pendingWriteDao().get("MEMORY", id)!!
        assertEquals("a retry must reuse the minted id", first.recordId, second.recordId)
        assertTrue("revision rises on every edit", second.revision > first.revision)
        assertEquals("one row per cache row", 1, db.pendingWriteDao().getAll().size)
    }

    @Test
    fun `a stale entity save cannot erase a committed link`() = runBlocking {
        val id = db.memoryDao().insert(MemoryEntity(key = "k", value = "v", type = "general"))
        val row = db.memoryDao().getByIdOnce(id)!!
        // The mirror stamps the link after a successful write.
        db.memoryDao().update(row.copy(vaultRecordId = "record-1", vaultRevision = 1))
        // A stale in-memory copy (link still null) is saved afterwards.
        db.memoryDao().update(row.copy(value = "changed", vaultRecordId = null, vaultRevision = 0))
        val after = db.memoryDao().getByIdOnce(id)!!
        assertEquals("the link guard restores the committed link", "record-1", after.vaultRecordId)
        assertTrue(after.vaultRevision >= 1)
    }

    @Test
    fun `device-local records never leave the phone`() = runBlocking {
        for (type in listOf("outcome", "procedure_outcome", "envobs_hypo", "harness_memory", "skill_usage")) {
            val id = db.memoryDao().insert(MemoryEntity(key = "k-$type", value = "v", type = type))
            assertNull("$type must not queue a MEMORY write", db.pendingWriteDao().get("MEMORY", id))
            assertNull("$type must not queue an ENVOBS write", db.pendingWriteDao().get("ENVOBS", id))
        }
        // A verified observation IS mirrored, under its own kind.
        val obs = db.memoryDao().insert(MemoryEntity(key = "obs", value = "{\"subject\":\"x\"}", type = "envobs"))
        assertNotNull(db.pendingWriteDao().get("ENVOBS", obs))
    }

    @Test
    fun `note create queues and note delete tombstones`() = runBlocking {
        val id = db.noteDao().insert(NoteEntity(title = "Groceries", content = "milk"))
        assertNotNull(db.pendingWriteDao().get("NOTE", id))
        db.noteDao().delete(db.noteDao().getById(id)!!)
        assertNull("the queued write is retired on delete", db.pendingWriteDao().get("NOTE", id))
        assertTrue("the delete itself queues a tombstone", db.pendingTombstoneDao().getAll().isNotEmpty())
    }
}
