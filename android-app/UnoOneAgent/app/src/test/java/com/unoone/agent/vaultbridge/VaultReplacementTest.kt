package com.unoone.agent.vaultbridge

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.unoone.agent.storage.db.UnoOneDatabase
import com.unoone.agent.storage.entity.MemoryEntity
import com.unoone.agent.storage.entity.NoteEntity
import com.unoone.agent.vault.MobileVaultRepository
import com.unoone.agent.vault.PrivateFileVaultIO
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.file.Files

/**
 * UnoOne has no password any more. A vault that was made with a typed password therefore cannot be
 * opened; a new one is made and everything on the phone is copied into it. Real Room, real triggers,
 * real vault crypto and files (as in FreshInstallBindingTest).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class VaultReplacementTest {
    private lateinit var db: UnoOneDatabase

    private lateinit var folder: java.io.File

    private fun useVaultAt(name: String): PrivateFileVaultIO {
        VaultConnection.lock()
        folder = Files.createTempDirectory(name).toFile()
        val io = PrivateFileVaultIO(folder)
        for ((field, value) in mapOf("privateIO" to io, "repository" to MobileVaultRepository(io))) {
            VaultConnection::class.java.getDeclaredField(field).apply { isAccessible = true }.set(null, value)
        }
        return io
    }

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), UnoOneDatabase::class.java)
            .allowMainThreadQueries().build()
    }
    @After fun tearDown() { VaultConnection.lock(); db.close() }

    private fun mirror() = VaultMirror(db.noteDao(), db.memoryDao(), db.pendingTombstoneDao(), { VaultConnection.writer() },
        "device", db.pendingWriteDao(), db.skillDao(), db.conversationTurnDao())
    private fun live() = VaultConnection.reader()!!.listRecordMetadata().filter { it["tombstone"] != true }.map { it["record_id"] as String }.toSet()

    @Test fun `a new vault replaces a password vault and receives everything the phone holds`() = runBlocking {
        // The old way: a vault made with a typed password, with rows already copied into it.
        useVaultAt("old-password-vault")
        VaultConnection.createLocal("a typed password of old".toByteArray(), db.pendingWriteDao().hasHistoricalAuthority())
        val note = db.noteDao().insert(NoteEntity(title = "kept", content = "a note from before"))
        val fact = db.memoryDao().insert(MemoryEntity(key = "fact:1", value = "the locker is 14", type = "life_fact", createdAt = 1, updatedAt = 1))
        val gone = db.noteDao().insert(NoteEntity(title = "deleted", content = "x"))
        val turn = db.conversationTurnDao().insert(com.unoone.agent.storage.entity.ConversationTurnEntity(sessionId = "s", role = "user", content = "hello", inputType = "typed"))
        // A kind of memory that is never copied to a vault must not be queued by the restart either.
        db.memoryDao().insert(MemoryEntity(key = "use:1", value = "x", type = "skill_usage", createdAt = 1, updatedAt = 1))
        mirror().drainBacklog()
        val oldIds = live()
        assertEquals(4, oldIds.size)
        db.noteDao().delete(db.noteDao().getById(gone)!!) // a delete still waiting to be told to the old vault
        val oldLink = db.noteDao().getById(note)!!.vaultRecordId
        assertTrue(oldLink in oldIds)
        assertTrue("rows linked to the old vault would hold a new vault back", db.pendingWriteDao().hasHistoricalAuthority())

        // Now: no password. The copy queue starts again, and a new vault is made.
        db.restartVaultOutbox()
        assertNull(db.noteDao().getById(note)!!.vaultRecordId)
        assertTrue(db.pendingTombstoneDao().getAll().isEmpty())
        assertEquals(setOf("NOTE", "MEMORY", "TRANSCRIPT"), db.pendingWriteDao().getAll().map { it.recordKind }.toSet())
        assertEquals(3, db.pendingWriteDao().getAll().size)
        assertTrue(db.pendingWriteDao().getAll().all { it.origin == "FRESH" })
        db.restartVaultOutbox() // doing it twice (a stop, then a restart) changes nothing
        assertEquals(3, db.pendingWriteDao().getAll().size)
        assertEquals("hello", db.conversationTurnDao().getById(turn)!!.content)
        assertFalse(db.pendingWriteDao().hasHistoricalAuthority())
        assertEquals("the rows themselves are untouched", "a note from before", db.noteDao().getById(note)!!.content)
        assertEquals("the locker is 14", db.memoryDao().getByIdOnce(fact)!!.value)

        val io = useVaultAt("new-phone-lock-vault")
        VaultConnection.createLocal("0f".repeat(32).toByteArray(), db.pendingWriteDao().hasHistoricalAuthority())
        assertEquals("${VaultConnection.localVaultId()}\nlocal\n", String(io.read("room-binding.txt"), Charsets.UTF_8))
        assertTrue(VaultConnection.isBridgeAllowed())
        mirror().drainBacklog()
        assertEquals(3, live().size)
        assertTrue("new records, not the old vault's", live().none { it in oldIds })
        assertNotEquals(oldLink, db.noteDao().getById(note)!!.vaultRecordId)
        assertTrue(db.pendingWriteDao().getAll().isEmpty())

        // Later edits and deletes go on working against the new vault.
        db.noteDao().delete(db.noteDao().getById(note)!!)
        mirror().drainBacklog()
        assertEquals(2, live().size)
    }

    @Test fun `a vault that was made but never bound can be bound afterwards and then receives the phone's rows`() = runBlocking {
        useVaultAt("unbound-vault")
        VaultConnection.createLocal("1e".repeat(32).toByteArray(), false)
        VaultConnection.lock()
        assertTrue(java.io.File(folder, "room-binding.txt").delete()) // as if stopped between writing the vault and writing its binding
        VaultConnection.unlock("1e".repeat(32).toByteArray())
        assertFalse(VaultConnection.isBridgeAllowed()); assertTrue(VaultConnection.bindingMissing())
        VaultConnection.bindLocal()
        assertTrue(VaultConnection.isBridgeAllowed()); assertFalse(VaultConnection.bindingMissing())
        db.noteDao().insert(NoteEntity(title = "n", content = "c"))
        mirror().drainBacklog()
        assertEquals(1, live().size)
        VaultConnection.lock()
        VaultConnection.unlock("1e".repeat(32).toByteArray())
        assertTrue("the binding is durable", VaultConnection.isBridgeAllowed())
    }
}
