package com.unoone.agent.vaultbridge

import com.unoone.agent.storage.cache.PassphraseCipher
import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardOpenOption.READ
import org.junit.Assert.*
import org.junit.Test
import org.junit.After

/** Real directory, repository, KDF, phone-key file transitions and binding. Only AndroidKeyStore is a test double. */
class StartupDirectoryTest : VaultOpening.Env {
    private val parent = Files.createTempDirectory("startup-sequence").toFile().canonicalFile
    private val vault = File(parent,"local-file-vault")
    private val keys = File(parent,"local-file-vault-key")
    private val cipher = object : PassphraseCipher {
        override fun encrypt(plaintext: ByteArray) = plaintext.copyOf()
        override fun decrypt(blob: ByteArray) = blob.copyOf()
    }
    private var interrupt = false
    private var fail = false
    private fun sync(dir: File) = FileChannel.open(dir.toPath(), READ).use { it.force(true) }
    override fun phoneLocked() = false
    override fun vaultExists() = VaultConnection.prepareDirectory(parent, ::sync)
    override fun deleteVaultFolder() = VaultConnection.prepareFresh(parent, ::sync)
    override fun historical() = false
    override fun restartOutbox() = error("unexpected reset")
    override fun keystoreWorks() = true
    override fun markReplaced() = error("unexpected replacement")
    override fun bindingMissing() = VaultConnection.bindingMissing()
    override fun bind() = VaultConnection.bindLocal()
    override fun open(vaultExists: Boolean) = PhoneLockKey(keys, cipher).open(vaultExists, { secret ->
        if (fail) error("interrupted before header")
        VaultConnection.createLocal(secret, false)
        if (interrupt) error("interrupted before promotion")
    }, { check(VaultConnection.unlock(it)) })
    private fun startup(): VaultOpening.Outcome { VaultConnection.lock(); return VaultOpening(this).run() }
    @After fun cleanup() { VaultConnection.lock(); parent.deleteRecursively() }
    @Test fun freshThenReopenAndMissingKeyPreservesHeader() {
        assertEquals(VaultOpening.Outcome.OPENED, startup())
        val id = requireNotNull(VaultConnection.localVaultId())
        val header = File(vault,"VAULT/header/header_a.json")
        val saved = header.readBytes()
        assertEquals(VaultOpening.Outcome.OPENED, startup())
        assertEquals(id,VaultConnection.localVaultId()); assertTrue(VaultConnection.isBridgeAllowed())
        assertTrue(File(keys,"phone-lock.key").delete())
        assertEquals(VaultOpening.Outcome.KEY_UNUSABLE, startup())
        assertArrayEquals(saved,header.readBytes()); assertFalse(VaultConnection.isUnlocked())
    }
    @Test fun retryBeforeCommitAndRecoveryAfterCommit() {
        assertTrue(File(vault,"VAULT/header").mkdirs())
        fail = true
        assertThrows(IllegalStateException::class.java) { startup() }
        assertTrue(File(keys,"phone-lock.key.pending").isFile)
        fail = false; interrupt = true
        assertThrows(IllegalStateException::class.java) { startup() }
        val id = requireNotNull(VaultConnection.localVaultId())
        assertTrue(File(vault,"room-binding.txt").delete())
        assertEquals(VaultOpening.Outcome.OPENED, startup()); assertEquals(id,VaultConnection.localVaultId())
        assertTrue(VaultConnection.isBridgeAllowed()); assertTrue(File(keys,"phone-lock.key").isFile)
    }
    @Test fun headerlessRecordsAreNeverDeleted() {
        val old = File(vault,"VAULT/records/old"); old.parentFile!!.mkdirs(); old.writeText("preserved")
        assertThrows(IllegalStateException::class.java) { startup() }
        assertEquals("preserved",old.readText()); assertFalse(keys.exists())
    }
}
