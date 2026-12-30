package com.unoone.agent.vaultbridge

/**
 * The order in which the phone's vault is opened, made, repaired or replaced. Every step that touches
 * the phone is behind [Env], so the order itself is tested without one.
 *
 * Rules it keeps:
 *  - nothing happens while the phone is locked;
 *  - automatic startup preserves missing keys and historical bindings. Only in legacy replacement mode
 *    (never selected by the Android startup path), a vault is deleted only when this phone can never open it (no key, or its keystore key is gone),
 *    and only after the keystore has been seen to work and the deletion has been written down;
 *  - what the phone holds is queued for copying BEFORE the old vault is deleted, so a stop at any point
 *    ends, on the next start, with a new vault that receives everything.
 */
class VaultOpening(private val env: Env, private val allowLegacyReplacement: Boolean = false) {
    interface Env {
        fun phoneLocked(): Boolean
        fun vaultExists(): Boolean
        /** Removes the vault folder: a vault that can never be opened, or a half-made folder that is not a vault. */
        fun deleteVaultFolder()
        /** Rows still tied to an earlier vault. */
        fun historical(): Boolean
        fun restartOutbox()
        fun keystoreWorks(): Boolean
        /** Written before the deletion, kept until the owner has seen it. */
        fun markReplaced()
        fun open(vaultExists: Boolean): PhoneLockKey.Result
        fun bindingMissing(): Boolean
        fun bind()
    }

    enum class Outcome { WAITING_FOR_PHONE, OPENED, KEY_UNUSABLE }

    fun run(): Outcome {
        if (env.phoneLocked()) return Outcome.WAITING_FOR_PHONE
        var result = if (env.vaultExists()) env.open(true) else makeNew()
        if (env.phoneLocked()) return Outcome.WAITING_FOR_PHONE
        if (result == PhoneLockKey.Result.NO_KEY) {
            if (!allowLegacyReplacement || !env.keystoreWorks()) return Outcome.KEY_UNUSABLE // nothing is deleted while a new key could not be made
            env.restartOutbox()
            env.markReplaced()
            env.deleteVaultFolder()
            result = makeNew()
        }
        if (result == PhoneLockKey.Result.KEY_UNUSABLE || result == PhoneLockKey.Result.NO_KEY) return Outcome.KEY_UNUSABLE
        // A stop between writing the vault and writing which database it belongs to: finish it now.
        if (env.bindingMissing()) {
            if (env.historical()) {
                if (!allowLegacyReplacement) return Outcome.KEY_UNUSABLE
                env.restartOutbox()
            }
            if (env.phoneLocked()) return Outcome.WAITING_FOR_PHONE
            env.bind()
        }
        return Outcome.OPENED
    }

    private fun makeNew(): PhoneLockKey.Result {
        // Looked at twice: a folder is cleared only when it really holds no vault.
        if (env.vaultExists()) return env.open(true)
        if (env.phoneLocked()) return PhoneLockKey.Result.KEY_UNUSABLE
        if (!allowLegacyReplacement && env.historical()) return PhoneLockKey.Result.KEY_UNUSABLE
        env.deleteVaultFolder()
        // No vault exists, so rows tied to an earlier one can only ever be copied afresh.
        if (env.historical()) {
            if (!allowLegacyReplacement) return PhoneLockKey.Result.KEY_UNUSABLE
            env.restartOutbox()
        }
        return if (env.vaultExists()) env.open(true) else env.open(false)
    }

    companion object {
        /** A refusal that passes by itself (free memory, another opening in flight) — not a broken key. */
        fun isTransient(e: Throwable): Boolean {
            var t: Throwable? = e
            repeat(6) {
                if (t is OutOfMemoryError) return true
                if (t?.message?.let { transient.containsMatchIn(it) } == true) return true
                t = t?.cause ?: return false
            }
            return false
        }
        private val transient = Regex("(?i)\\bmemory\\b|\\bRAM\\b|\\bheap\\b|already running|retry after app initialization")
    }
}
