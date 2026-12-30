package com.unoone.agent.vaultbridge

import com.unoone.agent.vaultbridge.PhoneLockKey.Result
import com.unoone.agent.vaultbridge.VaultOpening.Outcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The order of opening, making, repairing and replacing the phone's vault — and above all, when a vault may be deleted. */
class VaultOpeningTest {
    /** A phone in words: what exists, what the keystore does, and a log of everything that was done to it. */
    private class Phone(
        var locked: Boolean = false,
        var vault: Boolean = false,      // a real vault (it has its header)
        var debris: Boolean = false,     // a half-made folder with no header
        var key: Boolean = false,        // a key file that opens the vault
        var keyGone: Boolean = false,    // the keystore key behind the key file no longer exists
        var keystore: Boolean = true,
        var historical: Boolean = false,
        var binding: Boolean = true,
        var failOpen: Throwable? = null, // the vault refuses (memory, disk…)
    ) : VaultOpening.Env {
        val log = mutableListOf<String>()
        var replacedMarked = false
        var deletedVaults = 0
        override fun phoneLocked() = locked
        override fun vaultExists() = vault
        override fun deleteVaultFolder() { log += "delete"; if (vault) deletedVaults++; vault = false; debris = false; binding = true }
        override fun historical() = historical
        override fun restartOutbox() { log += "restart"; historical = false }
        override fun keystoreWorks() = keystore
        override fun markReplaced() { log += "mark"; replacedMarked = true }
        override fun open(vaultExists: Boolean): Result {
            log += if (vaultExists) "open" else "create"
            failOpen?.let { throw it }
            if (!vaultExists) {
                check(!debris) { "Vault root is not empty" }
                check(keystore) { "keystore refused" }
                check(!historical) { "a new vault must never be made while rows are tied to an old one" }
                vault = true; key = true; keyGone = false; return Result.CREATED
            }
            return when { !key || keyGone -> Result.NO_KEY; !keystore -> Result.KEY_UNUSABLE; else -> Result.OPENED }
        }
        override fun bindingMissing() = !binding
        override fun bind() { log += "bind"; binding = true }
    }
    private fun run(p: Phone) = VaultOpening(p, allowLegacyReplacement = true).run()

    @Test fun `nothing at all happens while the phone is locked`() {
        val p = Phone(locked = true, vault = true)
        assertEquals(Outcome.WAITING_FOR_PHONE, run(p)); assertTrue(p.log.isEmpty())
    }

    @Test fun `a new phone gets a vault, and a healthy vault is simply opened`() {
        val fresh = Phone()
        assertEquals(Outcome.OPENED, run(fresh)); assertEquals(listOf("delete", "create"), fresh.log); assertFalse(fresh.replacedMarked)
        val healthy = Phone(vault = true, key = true)
        assertEquals(Outcome.OPENED, run(healthy)); assertEquals(listOf("open"), healthy.log)
    }

    @Test fun `a password vault is replaced in the one safe order - queue the copy, write it down, delete, make new`() {
        val p = Phone(vault = true, historical = true)
        assertEquals(Outcome.OPENED, run(p))
        assertEquals(listOf("open", "restart", "mark", "delete", "delete", "create"), p.log) // the second delete finds nothing
        assertTrue(p.replacedMarked); assertEquals(1, p.deletedVaults)
    }

    @Test fun `a vault whose keystore key is gone for good is replaced too, instead of staying dead forever`() {
        val p = Phone(vault = true, key = true, keyGone = true)
        assertEquals(Outcome.OPENED, run(p)); assertTrue(p.replacedMarked); assertEquals(1, p.deletedVaults)
    }

    @Test fun `nothing is deleted when the keystore cannot make a new key`() {
        val p = Phone(vault = true, keystore = false)
        assertEquals(Outcome.KEY_UNUSABLE, run(p))
        assertEquals(listOf("open"), p.log); assertEquals(0, p.deletedVaults); assertFalse(p.replacedMarked)
    }

    @Test fun `a healthy vault is never deleted, whatever refuses`() {
        for (failure in listOf<Throwable?>(null, IllegalStateException("Not enough available system RAM"), java.io.IOException("disk"), OutOfMemoryError()))
            for (keystore in listOf(true, false)) for (binding in listOf(true, false)) for (historical in listOf(true, false)) {
                val p = Phone(vault = true, key = true, keystore = keystore, binding = binding, historical = historical, failOpen = failure)
                try { run(p) } catch (_: Throwable) { }
                assertEquals("failure=$failure keystore=$keystore", 0, p.deletedVaults); assertTrue(p.vault); assertFalse(p.replacedMarked)
            }
    }

    @Test fun `a failure after the deletion leaves it written down, and the next start finishes the job`() {
        val p = Phone(vault = true, historical = true)
        p.failOpen = null
        val env = object : VaultOpening.Env by p {
            override fun open(vaultExists: Boolean): Result { if (!vaultExists) throw IllegalStateException("Not enough available system RAM"); return p.open(vaultExists) }
        }
        try { VaultOpening(env, allowLegacyReplacement = true).run(); fail() } catch (e: IllegalStateException) { assertTrue(VaultOpening.isTransient(e)) }
        assertTrue("the owner is still told", p.replacedMarked); assertFalse(p.vault); assertFalse("the copy was queued before the deletion", p.historical)
        assertEquals(Outcome.OPENED, run(p)); assertTrue(p.vault)
    }

    @Test fun `a half-made folder is cleared and a vault is made, instead of failing forever`() {
        val p = Phone(debris = true)
        assertEquals(Outcome.OPENED, run(p)); assertEquals(listOf("delete", "create"), p.log); assertEquals(0, p.deletedVaults)
    }

    @Test fun `rows tied to a vault that no longer exists are queued afresh, so the new vault is never left paused`() {
        val p = Phone(historical = true)
        assertEquals(Outcome.OPENED, run(p)); assertEquals(listOf("delete", "restart", "create"), p.log)
    }

    @Test fun `a vault that was made but never bound is bound on the next opening`() {
        val p = Phone(vault = true, key = true, binding = false)
        assertEquals(Outcome.OPENED, run(p)); assertEquals(listOf("open", "bind"), p.log)
        val q = Phone(vault = true, key = true, binding = false, historical = true)
        assertEquals(Outcome.OPENED, run(q)); assertEquals(listOf("open", "restart", "bind"), q.log)
    }

    @Test fun `the vault's real refusals for memory are told apart from a broken key`() {
        for (m in listOf("Not enough available system RAM for the existing vault KDF; close models/apps and retry. No weaker encryption used.",
            "Vault KDF is already running; retry when it finishes", "Java heap is insufficient for the vault KDF", "not enough memory",
            "Vault memory admission is unavailable; retry after app initialization"))
            assertTrue(m, VaultOpening.isTransient(IllegalStateException(m)))
        assertTrue(VaultOpening.isTransient(OutOfMemoryError()))
        assertTrue("found inside a wrapping error too", VaultOpening.isTransient(RuntimeException("open failed", IllegalStateException("Not enough available system RAM"))))
        for (m in listOf("wrong secret", "Vault root is not empty", "header authentication failed", "Vault opening cancelled by lock"))
            assertFalse(m, VaultOpening.isTransient(IllegalStateException(m)))
    }
    @Test fun `automatic startup never replaces missing keys or historical records`() {
        for (p in listOf(Phone(vault=true), Phone(vault=true, key=true, keyGone=true), Phone(historical=true),
            Phone(vault=true, key=true, historical=true, binding=false))) {
            assertEquals(Outcome.KEY_UNUSABLE, VaultOpening(p).run())
            assertTrue(p.log.all { it == "open" })
        }
    }
    @Test fun lockDuringStartupWaitsForUnlock() {
        val phone = Phone(); var calls = 0
        val env = object : VaultOpening.Env by phone { override fun phoneLocked() = ++calls > 1 }
        assertEquals(Outcome.WAITING_FOR_PHONE,VaultOpening(env).run()); assertTrue(phone.log.isEmpty())
    }
}
