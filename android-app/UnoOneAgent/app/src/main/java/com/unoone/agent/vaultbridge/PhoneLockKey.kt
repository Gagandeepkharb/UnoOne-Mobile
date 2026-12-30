package com.unoone.agent.vaultbridge

import com.unoone.agent.storage.cache.PassphraseCipher
import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.security.SecureRandom

/**
 * The vault has no UnoOne password. Its secret is random, made on this phone, and kept wrapped by a
 * key in the phone's keystore — so the phone's own PIN, pattern or fingerprint is what stands in
 * front of the vault.
 *
 * Plain logic (files + a cipher), so it runs in JVM tests and can be carried to another platform's
 * keychain unchanged.
 */
class PhoneLockKey(
    dir: File,
    private val cipher: PassphraseCipher,
    private val random: (Int) -> ByteArray = { n -> ByteArray(n).also(SecureRandom()::nextBytes) },
    /** True when a stored key should be wrapped again (a stronger keystore key has become possible). */
    private val stale: (ByteArray) -> Boolean = { false },
) {
    /** NO_KEY: the vault can never be opened by this phone (no key file, or the keystore key is gone for good). */
    enum class Result { CREATED, OPENED, NO_KEY, KEY_UNUSABLE }

    /** The keystore key that wrapped the secret no longer exists. Unlike "the phone is locked", this never heals. */
    class KeyGone : Exception("The keystore key for this vault no longer exists")

    private val kept = File(dir, "phone-lock.key")
    private val pending = File(dir, "phone-lock.key.pending")

    /**
     * [create] and [unlock] receive a copy of the secret and may wipe it; they throw when they fail.
     * A new secret is written as "pending" before the vault is created and kept only after it exists,
     * so a stop in between never leaves a vault nobody can open. An older kept key is left alone until
     * the new one replaces it.
     */
    fun open(vaultExists: Boolean, create: (ByteArray) -> Unit, unlock: (ByteArray) -> Unit): Result {
        if (!vaultExists) {
            val secret = hex(random(32))
            try {
                write(pending, cipher.encrypt(secret))
                create(secret.copyOf())
                promote()
                return Result.CREATED
            } finally { secret.fill(0) }
        }
        val files = listOf(kept, pending).filter { it.isFile }
        if (files.isEmpty()) return Result.NO_KEY
        var failure: Exception? = null
        var gone = 0
        for (file in files) {
            val blob = file.readBytes()
            val secret = try { cipher.decrypt(blob) } catch (_: KeyGone) { gone++; continue } catch (_: Exception) { continue }
            try {
                unlock(secret.copyOf())
                // The vault is open. Tidying the key files is best effort: a failure here must not close it.
                try {
                    if (file == pending) promote() else if (stale(blob)) write(kept, cipher.encrypt(secret))
                } catch (_: Exception) { }
                return Result.OPENED
            } catch (e: Exception) { failure = e } finally { secret.fill(0) }
        }
        // The vault refused (for example: not enough free memory right now) — that is the caller's to report.
        failure?.let { throw it }
        return if (gone == files.size) Result.NO_KEY else Result.KEY_UNUSABLE
    }

    private fun promote() {
        val tmp = File(kept.parentFile, kept.name + ".tmp")
        tmp.delete()
        // rename() replaces the old kept key in one step where the filesystem allows it.
        if (!pending.renameTo(kept)) { kept.delete(); check(pending.renameTo(kept)) { "Could not keep the vault key" } }
        syncDir(kept.parentFile)
    }

    private fun write(file: File, bytes: ByteArray) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        java.io.FileOutputStream(tmp).use { it.write(bytes); it.fd.sync() }
        if (!tmp.renameTo(file)) { file.delete(); check(tmp.renameTo(file)) { "Could not store the vault key" } }
        syncDir(file.parentFile)
    }

    /** Makes the rename itself durable, so a power cut cannot leave a vault whose key file was lost. */
    private fun syncDir(dir: File?) {
        try { FileChannel.open((dir ?: return).toPath(), StandardOpenOption.READ).use { it.force(true) } } catch (_: Exception) { }
    }

    private fun hex(bytes: ByteArray): ByteArray {
        val out = ByteArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            out[i * 2] = "0123456789abcdef"[v ushr 4].code.toByte(); out[i * 2 + 1] = "0123456789abcdef"[v and 15].code.toByte()
        }
        bytes.fill(0)
        return out
    }
}

/**
 * Two keystore keys behind one face. "Bound" works only while the phone is unlocked; it is used where the
 * system supports that reliably. "Plain" is an ordinary key that never leaves this phone. The first byte
 * of every stored blob says which one wrapped it, so what was stored is always known — never guessed.
 */
class PhoneLockCipher(
    private val bound: PassphraseCipher,
    private val plain: PassphraseCipher,
    private val canBind: () -> Boolean,
    private val hasBound: () -> Boolean,
    private val hasPlain: () -> Boolean,
) : PassphraseCipher {
    override fun encrypt(plaintext: ByteArray): ByteArray {
        if (canBind()) try { return byteArrayOf(BOUND) + bound.encrypt(plaintext) } catch (_: Exception) { }
        return byteArrayOf(PLAIN) + plain.encrypt(plaintext)
    }

    override fun decrypt(blob: ByteArray): ByteArray {
        require(blob.size > 1) { "wrapped blob too short" }
        val body = blob.copyOfRange(1, blob.size)
        return when (blob[0]) {
            BOUND -> { if (!hasBound()) throw PhoneLockKey.KeyGone(); bound.decrypt(body) }
            PLAIN -> { if (!hasPlain()) throw PhoneLockKey.KeyGone(); plain.decrypt(body) }
            else -> throw IllegalArgumentException("unknown key kind")
        }
    }

    /** A plainly wrapped secret is wrapped again under the bound key once that is possible. */
    fun stale(blob: ByteArray): Boolean = blob.isNotEmpty() && blob[0] == PLAIN && canBind()
    fun isBound(blob: ByteArray): Boolean = blob.isNotEmpty() && blob[0] == BOUND

    companion object { const val BOUND: Byte = 'B'.code.toByte(); const val PLAIN: Byte = 'P'.code.toByte() }
}
