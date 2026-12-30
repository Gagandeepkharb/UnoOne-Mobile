package com.unoone.agent.vaultbridge

import com.unoone.agent.storage.cache.PassphraseCipher
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** The vault has no UnoOne password: its secret is made on the phone and kept by the phone's own lock. */
class PhoneLockKeyTest {
    @get:Rule val tmp = TemporaryFolder()

    /** Stands in for the phone's keystore: usable only while "unlocked". */
    private class Lock : PassphraseCipher {
        var phoneUnlocked = true
        override fun encrypt(plaintext: ByteArray): ByteArray { check(phoneUnlocked); return plaintext.map { (it.toInt() xor 0x5A).toByte() }.toByteArray() }
        override fun decrypt(blob: ByteArray): ByteArray { check(phoneUnlocked); return blob.map { (it.toInt() xor 0x5A).toByte() }.toByteArray() }
    }

    private val lock = Lock()
    private fun dir() = File(tmp.root, "key")
    private fun key() = PhoneLockKey(dir(), lock)
    private val never: (ByteArray) -> Unit = { fail("must not be called") }

    @Test fun `a new vault gets a random secret nobody typed, and the phone opens it afterwards`() {
        var made: ByteArray? = null
        assertEquals(PhoneLockKey.Result.CREATED, key().open(false, create = { made = it.copyOf(); it.fill(0) }, unlock = never))
        assertEquals(64, made!!.size)
        assertTrue(String(made!!).matches(Regex("[0-9a-f]{64}")))
        assertTrue(File(dir(), "phone-lock.key").isFile); assertFalse(File(dir(), "phone-lock.key.pending").exists())
        assertFalse("the secret is never stored in the clear", String(File(dir(), "phone-lock.key").readBytes(), Charsets.ISO_8859_1).contains(String(made!!)))
        var used: ByteArray? = null
        assertEquals(PhoneLockKey.Result.OPENED, key().open(true, create = never, unlock = { used = it.copyOf(); it.fill(0) }))
        assertArrayEquals(made, used)
        var other: ByteArray? = null
        PhoneLockKey(File(tmp.root, "second"), lock).open(false, create = { other = it.copyOf() }, unlock = never)
        assertFalse("every vault has its own secret", made!!.contentEquals(other))
    }

    @Test fun `while the phone is locked the vault cannot be opened and nothing is lost`() {
        key().open(false, create = { }, unlock = never)
        val before = File(dir(), "phone-lock.key").readBytes()
        lock.phoneUnlocked = false
        assertEquals(PhoneLockKey.Result.KEY_UNUSABLE, key().open(true, create = never, unlock = never))
        assertArrayEquals(before, File(dir(), "phone-lock.key").readBytes())
        lock.phoneUnlocked = true
        assertEquals(PhoneLockKey.Result.OPENED, key().open(true, create = never, unlock = { }))
    }

    @Test fun `a stop between making the vault and keeping its key still leaves a vault that opens`() {
        var made: ByteArray? = null
        key().open(false, create = { made = it.copyOf() }, unlock = never)
        assertTrue(File(dir(), "phone-lock.key").renameTo(File(dir(), "phone-lock.key.pending"))) // as if stopped before the key was kept
        var used: ByteArray? = null
        assertEquals(PhoneLockKey.Result.OPENED, key().open(true, create = never, unlock = { used = it.copyOf() }))
        assertArrayEquals(made, used)
        assertTrue(File(dir(), "phone-lock.key").isFile); assertFalse(File(dir(), "phone-lock.key.pending").exists())
    }

    @Test fun `a vault that could not be made is made again with a new secret, and only that secret is ever used`() {
        try { key().open(false, create = { error("disk full") }, unlock = never); fail() } catch (_: IllegalStateException) { }
        assertFalse("nothing is kept for a vault that was never made", File(dir(), "phone-lock.key").exists())
        var made: ByteArray? = null
        assertEquals(PhoneLockKey.Result.CREATED, key().open(false, create = { made = it.copyOf() }, unlock = never))
        var used: ByteArray? = null
        key().open(true, create = never, unlock = { used = it.copyOf() })
        assertArrayEquals(made, used)
        assertFalse(File(dir(), "phone-lock.key.pending").exists())
    }

    @Test fun `a vault made with a typed password is reported as having no key, and nothing is asked or written`() {
        assertEquals(PhoneLockKey.Result.NO_KEY, key().open(true, create = never, unlock = never))
        assertFalse(dir().exists())
    }

    /** A stop is tried at every step of making a vault; the next start must open it or make it — never report "no key". */
    @Test fun `a stop at any step of making a vault never leaves a vault without its key`() {
        class Stop : RuntimeException()
        for (point in 0..3) {
            val d = File(tmp.root, "stop$point"); var vault: ByteArray? = null
            val stopping = object : PassphraseCipher by lock {
                override fun encrypt(plaintext: ByteArray): ByteArray { if (point == 0) throw Stop(); return lock.encrypt(plaintext) }
            }
            // An older kept key from a vault that is gone must not confuse the next start either.
            if (point == 3) { d.mkdirs(); File(d, "phone-lock.key").writeBytes(lock.encrypt("0".repeat(64).toByteArray())) }
            try {
                PhoneLockKey(d, stopping).open(false, create = { if (point == 1) throw Stop(); vault = it.copyOf(); if (point >= 2) throw Stop() }, unlock = never)
            } catch (_: Stop) { }
            val again = PhoneLockKey(d, lock)
            val result = again.open(vault != null, create = { vault = it.copyOf() },
                unlock = { if (!it.contentEquals(vault)) error("wrong secret") })
            assertTrue("stop $point → $result", result == PhoneLockKey.Result.OPENED || result == PhoneLockKey.Result.CREATED)
            assertEquals("stop $point", PhoneLockKey.Result.OPENED,
                PhoneLockKey(d, lock).open(true, create = never, unlock = { if (!it.contentEquals(vault)) error("wrong secret") }))
        }
    }

    @Test fun `an older kept key is not destroyed just because the vault was not seen`() {
        var made: ByteArray? = null
        key().open(false, create = { made = it.copyOf() }, unlock = never)
        // The vault is wrongly reported absent once, and making a new one then fails.
        try { key().open(false, create = { error("vault root is not empty") }, unlock = never); fail() } catch (_: IllegalStateException) { }
        var used: ByteArray? = null
        assertEquals(PhoneLockKey.Result.OPENED, key().open(true, create = never, unlock = { if (!it.contentEquals(made)) error("wrong secret"); used = it.copyOf() }))
        assertArrayEquals(made, used)
    }

    @Test fun `a keystore key that is gone for good is told apart from a phone that is only locked`() {
        key().open(false, create = { }, unlock = never)
        val gone = object : PassphraseCipher by lock { override fun decrypt(blob: ByteArray): ByteArray = throw PhoneLockKey.KeyGone() }
        assertEquals(PhoneLockKey.Result.NO_KEY, PhoneLockKey(dir(), gone).open(true, create = never, unlock = never))
        lock.phoneUnlocked = false
        assertEquals(PhoneLockKey.Result.KEY_UNUSABLE, key().open(true, create = never, unlock = never))
    }

    @Test fun `tidying the key files can fail without closing a vault that opened`() {
        key().open(false, create = { }, unlock = never)
        assertTrue(File(dir(), "phone-lock.key").renameTo(File(dir(), "phone-lock.key.pending")))
        File(dir(), "phone-lock.key").mkdir(); File(dir(), "phone-lock.key/x").writeText("in the way") // the rename cannot succeed
        assertEquals(PhoneLockKey.Result.OPENED, key().open(true, create = never, unlock = { }))
    }

    @Test fun `the stored key says which keystore key wrapped it, and moves to the phone-lock key when that becomes possible`() {
        var secure = false
        val bound = Lock(); val plain = Lock(); var boundExists = true
        val cipher = PhoneLockCipher(bound, plain, canBind = { secure }, hasBound = { boundExists }, hasPlain = { true })
        val k = { PhoneLockKey(dir(), cipher, stale = cipher::stale) }
        var made: ByteArray? = null
        k().open(false, create = { made = it.copyOf() }, unlock = never)
        val file = File(dir(), "phone-lock.key")
        assertFalse("no screen lock, or an older Android: the ordinary key", cipher.isBound(file.readBytes()))
        k().open(true, create = never, unlock = { })
        assertFalse(cipher.isBound(file.readBytes()))
        secure = true // a screen lock now exists on a phone that supports it
        var used: ByteArray? = null
        assertEquals(PhoneLockKey.Result.OPENED, k().open(true, create = never, unlock = { used = it.copyOf() }))
        assertTrue("wrapped again under the phone-lock key", cipher.isBound(file.readBytes()))
        assertArrayEquals(made, used)
        bound.phoneUnlocked = false
        assertEquals("phone locked: not usable, not gone", PhoneLockKey.Result.KEY_UNUSABLE, k().open(true, create = never, unlock = never))
        bound.phoneUnlocked = true; boundExists = false
        assertEquals("the system removed the key: gone for good", PhoneLockKey.Result.NO_KEY, k().open(true, create = never, unlock = never))
        // A phone-lock key that cannot be made falls back openly: the blob is marked plain, never mislabelled.
        val failing = PhoneLockCipher(object : PassphraseCipher by bound { override fun encrypt(plaintext: ByteArray): ByteArray = error("refused") },
            plain, canBind = { true }, hasBound = { true }, hasPlain = { true })
        assertFalse(failing.isBound(failing.encrypt(byteArrayOf(1))))
    }

    @Test fun `a vault that refuses for another reason says so and keeps its key`() {
        key().open(false, create = { }, unlock = never)
        try { key().open(true, create = never, unlock = { error("not enough memory") }); fail() }
        catch (e: IllegalStateException) { assertEquals("not enough memory", e.message) }
        assertEquals(PhoneLockKey.Result.OPENED, key().open(true, create = never, unlock = { }))
    }

    @Test fun `every vault state has its own words, and none asks for an UnoOne password`() {
        val s = LocalVaultSetup.State()
        val open = s.copy(checked = true, exists = true, unlocked = true)
        assertEquals("Vault: opening…", LocalVaultWording.status(s))
        assertEquals("Vault: not made yet", LocalVaultWording.status(s.copy(checked = true)))
        assertEquals("Vault closed", LocalVaultWording.status(s.copy(checked = true, exists = true)))
        assertEquals("Vault open", LocalVaultWording.status(open))
        assertEquals("Vault open · this phone has no screen lock", LocalVaultWording.status(open.copy(noScreenLock = true)))
        assertEquals("Vault open · not copying", LocalVaultWording.status(open.copy(message = LocalVaultSetup.PAUSED)))
        assertTrue(LocalVaultWording.status(open.copy(replacedNotice = true)).contains("earlier vault replaced"))
        assertTrue("a deletion is shown even when the new vault is not there yet",
            LocalVaultWording.status(s.copy(checked = true, replacedNotice = true)).contains("earlier vault deleted"))
        assertEquals("open · this phone has no screen lock", LocalVaultWording.short(open.copy(noScreenLock = true)))
        assertEquals("closed", LocalVaultWording.short(s.copy(checked = true, exists = true)))
        for (t in listOf(LocalVaultSetup.OPEN, LocalVaultSetup.WAITING_FOR_PHONE, LocalVaultSetup.LOCKED_WITH_PHONE, LocalVaultSetup.CANNOT_OPEN,
            LocalVaultSetup.NO_MEMORY, LocalVaultSetup.REPLACED_DONE, LocalVaultSetup.REPLACED_NOT_YET, LocalVaultSetup.replacedCopying(3), LocalVaultWording.EXPLAIN))
            assertFalse(t, Regex("(?i)choose|create a password|enter|12\\+|your password").containsMatchIn(t))
        // What was deleted is said in every "replaced" text; "copied" is said only when nothing is waiting.
        for (t in listOf(LocalVaultSetup.REPLACED_DONE, LocalVaultSetup.REPLACED_NOT_YET, LocalVaultSetup.replacedCopying(1))) assertTrue(t, t.contains("it was deleted"))
        assertFalse(LocalVaultSetup.REPLACED_NOT_YET.contains("were copied")); assertFalse(LocalVaultSetup.replacedCopying(2).contains("were copied"))
        assertTrue(LocalVaultSetup.replacedCopying(1).contains("1 item is still waiting")); assertTrue(LocalVaultSetup.replacedCopying(2).contains("2 items are still waiting"))
        assertFalse("a failure after a deletion never says nothing was deleted", LocalVaultSetup.REPLACED_NOT_YET.contains("Nothing was"))
    }

    @Test fun `the lock is looked for as long as the screen stays off`() {
        assertEquals(15_000L, PhoneLockWatcher.waitMs(0)); assertEquals(15_000L, PhoneLockWatcher.waitMs(123))
        assertEquals(300_000L, PhoneLockWatcher.waitMs(124)); assertEquals(300_000L, PhoneLockWatcher.waitMs(100_000))
    }
}
