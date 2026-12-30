package com.unoone.agent.vaultbridge

import android.content.Context
import android.system.Os
import android.system.OsConstants
import com.unoone.agent.vault.*
import java.io.File

/** Default writable destination is this installation's private file vault, never SAF/Power.
 * All session-bound calls serialize with lock/replace. Previously handed-out handles fail
 * after lock instead of encrypting with a zeroized key. Secret byte arrays are consumed.
 * State reads (isUnlocked, isBridgeAllowed) never wait: screens poll them while a vault is being opened.
 * Room remains independently encrypted and usable while this extra file vault is locked.
 */
object VaultConnection {
    private val revocation = java.util.concurrent.atomic.AtomicLong()
    @Volatile private var sessionGeneration = -1L
    fun revoke(): Long = revocation.incrementAndGet()
    /** Read-only epoch for user-invoked socket sessions; lock/unlock invalidates old work. */
    fun sessionEpoch(): Long = revocation.get()
    @Synchronized fun closeRevoked(ticket: Long) { if (revocation.get() == ticket) lock() }

    private var repository: MobileVaultRepository? = null
    @Volatile private var session: VaultSession? = null
    private var privateIO: PrivateFileVaultIO? = null
    @Volatile private var bridgeAllowed = false

    @Synchronized fun prepareLocal(context: Context): Boolean =
        prepareDirectory(context.noBackupFilesDir.canonicalFile, ::syncDirectory)

    // Both production and the filesystem integration tests enter through this boundary.
    // Publish the pair only after both constructors succeed. Never reuse a previous root.
    @Synchronized internal fun prepareDirectory(parent: File, sync: (File) -> Unit): Boolean {
        check(session == null) { "Cannot change storage while the vault is open" }
        val io = PrivateFileVaultIO(File(parent, "local-file-vault"), sync)
        val repo = MobileVaultRepository(io)
        val exists = io.exists("VAULT/header/header_a.json") || io.exists("VAULT/header/header_b.json")
        privateIO = io
        repository = repo
        return exists
    }

    // Startup never recursively deletes data. An empty root is already suitable for create().
    // A crash before the first header commit can leave empty directories: remove ONLY those.
    @Synchronized internal fun prepareFresh(parent: File, sync: (File) -> Unit) {
        check(!prepareDirectory(parent, sync)) { "An existing vault must be opened, not replaced" }
        val root = File(parent, "local-file-vault")
        for (relative in listOf("VAULT/header", "VAULT")) {
            val dir = File(root, relative)
            if (java.nio.file.Files.isDirectory(dir.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS) &&
                dir.canonicalFile == dir.absoluteFile && dir.list()?.isEmpty() == true) {
                java.nio.file.Files.delete(dir.toPath())
                sync(checkNotNull(dir.parentFile))
            }
        }
        check(root.list()?.isEmpty() == true && !File(parent, "local-file-vault.deleting").exists() &&
            !File(parent, "local-file-vault-key/phone-lock.key").exists()) { "Vault recovery required; original files retained" }
    }
    internal fun prepareFresh(context: Context) = prepareFresh(context.noBackupFilesDir.canonicalFile, ::syncDirectory)

    /** Only after checking historical Room links/pending operations, without modifying them. */
    @Synchronized fun createLocal(password: ByteArray, historicalLinksOrPending: Boolean) {
        var opened: VaultSession? = null
        val ticket = revocation.incrementAndGet()
        try {
            check(session == null)
            opened = checkNotNull(repository).create(password)
            // Durable local binding, NOT a capability grant and never accepted from peer JSON.
            val binding = "${opened.vaultId}\n${if (historicalLinksOrPending) "migration-required" else "local"}\n"
            privateIO!!.write("room-binding.txt", binding.toByteArray())
            check(ticket == revocation.get()) { "Vault opening cancelled by lock" }
            sessionGeneration = ticket
            session = opened
            bridgeAllowed = !historicalLinksOrPending
        } catch (e: Exception) {
            opened?.close()
            throw e
        } finally { password.fill(0) }
    }

    @Synchronized fun unlock(password: ByteArray): Boolean {
        lock()
        val ticket = revocation.get()
        return try {
            val opened = checkNotNull(repository).unlock(password)
            if (ticket != revocation.get()) { opened.close(); error("Vault opening cancelled by lock") }
            sessionGeneration = ticket
            session = opened
            bridgeAllowed = try {
                String(privateIO!!.read("room-binding.txt"), Charsets.UTF_8) == "${opened.vaultId}\nlocal\n"
            } catch (_: Exception) { false } // interruption/unknown binding never drains historical work
            true
        } finally { password.fill(0) }
    }

    fun isUnlocked(): Boolean = session != null && sessionGeneration == revocation.get()
    fun isBridgeAllowed(): Boolean = isUnlocked() && bridgeAllowed

    /** True when an open vault has no record of which database it belongs to (a stop right after it was made). */
    @Synchronized fun bindingMissing(): Boolean = session != null && privateIO?.exists("room-binding.txt") == false

    /** Finishes what creation would have written. Only for a vault this phone made and has just opened. */
    @Synchronized fun bindLocal() {
        val active = checkNotNull(session)
        privateIO!!.write("room-binding.txt", "${active.vaultId}\nlocal\n".toByteArray())
        bridgeAllowed = true
    }
    @Synchronized fun localVaultId(): String? = session?.vaultId

    @Synchronized fun writer(): VaultRecordWriter? {
        val active = session ?: return null
        if (!isBridgeAllowed()) return null
        val repo = repository ?: return null
        return object : VaultRecordWriter {
            override fun writeRecord(fields: Map<String, Any?>, content: ByteArray): String = synchronized(this@VaultConnection) {
                check(session === active && isBridgeAllowed()) { "Vault locked or changed" }
                repo.writeRecord(active, fields, content)
            }
            override fun tombstone(vaultRecordId: String, deletedAtIso: String) = synchronized(this@VaultConnection) {
                check(session === active && isBridgeAllowed()) { "Vault locked or changed" }
                repo.tombstoneRecord(active, vaultRecordId, deletedAtIso)
            }
        }
    }

    @Synchronized fun reader(): VaultRecordReader? {
        val active = session ?: return null
        if (!isBridgeAllowed()) return null
        val repo = repository ?: return null
        return object : VaultRecordReader {
            override fun listRecordMetadata(): List<Map<String, Any?>> = synchronized(this@VaultConnection) {
                check(session === active && isBridgeAllowed()) { "Vault locked or changed" }
                repo.listRecordMetadata(active)
            }
            override fun readRecord(recordId: String): Pair<Map<String, Any?>, ByteArray> = synchronized(this@VaultConnection) {
                check(session === active && isBridgeAllowed()) { "Vault locked or changed" }
                repo.readRecord(active, recordId)
            }
        }
    }

    @Synchronized fun lock() {
        revoke()
        session?.close()
        session = null
        bridgeAllowed = false
    }

    private fun syncDirectory(directory: File) {
        val fd = Os.open(directory.absolutePath, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW, 0)
        try {
            require(OsConstants.S_ISDIR(Os.fstat(fd).st_mode)) { "Vault sync target is not a directory" }
            Os.fsync(fd)
        } finally { Os.close(fd) }
    }
}
