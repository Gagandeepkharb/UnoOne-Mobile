package com.unoone.agent.vaultbridge

import android.content.Context
import androidx.core.content.edit
import androidx.room.withTransaction
import com.unoone.agent.UnoOneApplication
import com.unoone.agent.di.DatabaseProvider
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * The phone's own vault. There is no UnoOne password: the vault is made by itself and opens with the
 * phone's own lock (see [PhoneLockKey], [VaultOpening]). UnoOne never closes it on its own — it closes
 * only when the phone locks, and opens again when UnoOne is next used on the unlocked phone.
 *
 * One opening runs at a time; nothing here waits on the main thread.
 */
object LocalVaultSetup {
    data class State(
        val checked: Boolean = false,
        val exists: Boolean = false,
        val unlocked: Boolean = false,
        val busy: Boolean = false,
        val message: String? = null,
        val noScreenLock: Boolean = false,
        /** An earlier vault was deleted and replaced; shown until the owner has seen it. */
        val replacedNotice: Boolean = false,
    )
    private val mutable = MutableStateFlow(State())
    val state = mutable.asStateFlow()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val generation = AtomicLong()
    private val lane = Mutex()
    private val queued = AtomicBoolean(false)
    @Volatile private var wantsOpen = false
    @Volatile private var retries = 0

    // 2026-11-15 owner D1 (side-panel organization): the vault dialog lives in the MainActivity
    // sheet above the NavHost, so a Settings/side-panel row cannot navigate a route to it. A
    // monotonically increasing request counter is the whole bridge: any surface raises a request,
    // LocalVaultPanel's collector opens the SAME dialog (no duplicate vault UI anywhere).
    private val mutablePanelRequests = MutableStateFlow(0L)
    val panelOpenRequests = mutablePanelRequests.asStateFlow()

    fun requestPanelOpen() { mutablePanelRequests.value += 1 }

    const val OPEN = "Vault open. It opens and locks with this phone's own screen lock — there is no UnoOne password."
    const val OPEN_NO_SCREEN_LOCK = "Vault open. This phone has no screen lock, so anyone holding it can open UnoOne. Set a screen lock in the phone's settings to protect it."
    const val WAITING_FOR_PHONE = "The vault opens when this phone is unlocked."
    const val LOCKED_WITH_PHONE = "Locked with the phone. It opens again when you unlock the phone and open UnoOne."
    const val RECOVERY = "Vault needs attention. The original data is retained. Do not clear storage or uninstall UnoOne."
    const val CANNOT_OPEN = "UnoOne could not open the vault just now. Nothing was deleted. It will try again the next time UnoOne is opened."
    const val NO_MEMORY = "Not enough free memory to open the vault right now. UnoOne will try again shortly, and whenever it is opened. Everything is kept."
    const val PAUSED = "Vault open, but it does not match this phone's records, so nothing is being copied into it. Nothing was deleted."
    private const val REPLACED_WHY = "The earlier vault could not be opened without a password, and UnoOne no longer has one, so it was deleted."
    const val REPLACED_DONE = "$REPLACED_WHY A new vault was made, and your notes, memories, skills and conversations were copied into it from this phone."
    const val REPLACED_NOT_YET = "$REPLACED_WHY The new vault could not be made yet; UnoOne will try again when it is next opened. Your notes, memories, skills and conversations are safe on this phone."
    fun replacedCopying(waiting: Int) = "$REPLACED_WHY A new vault was made. $waiting item${if (waiting == 1) " is" else "s are"} still waiting to be copied into it; they are safe on this phone."

    private const val PREFS = "unoone_vault_state"
    private const val KEY_REPLACED = "replaced_notice"
    private fun prefs(app: Context) = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun replacedNotice(app: Context) = prefs(app).getBoolean(KEY_REPLACED, false)

    /** The owner has read that an earlier vault was replaced. */
    fun acknowledgeReplaced(context: Context) {
        val app = context.applicationContext
        prefs(app).edit { remove(KEY_REPLACED) }
        val now = mutable.value
        mutable.value = now.copy(replacedNotice = false, message = if (now.unlocked && now.message != PAUSED) openText(app) else now.message)
    }

    private fun cipherFor(app: Context): PhoneLockCipher {
        val bound = com.unoone.agent.storage.cache.KeystorePassphraseCipher(
            com.unoone.agent.storage.cache.KeystorePassphraseCipher.PHONE_LOCK_ALIAS, unlockedDeviceRequired = true)
        val plain = com.unoone.agent.storage.cache.KeystorePassphraseCipher(
            com.unoone.agent.storage.cache.KeystorePassphraseCipher.PHONE_PLAIN_ALIAS)
        return PhoneLockCipher(bound, plain,
            // Before Android 15 the system deletes such keys when the screen lock is removed and refuses them after a
            // face unlock, which would leave a vault nobody can open. There the ordinary key is used instead.
            canBind = { android.os.Build.VERSION.SDK_INT >= 35 && keyguard(app)?.isDeviceSecure == true },
            hasBound = { bound.hasKey() }, hasPlain = { plain.hasKey() })
    }

    private fun keyguard(app: Context) = app.getSystemService(Context.KEYGUARD_SERVICE) as? android.app.KeyguardManager
    private fun noScreenLock(app: Context) = keyguard(app)?.isDeviceSecure == false
    private fun openText(app: Context) = if (noScreenLock(app)) OPEN_NO_SCREEN_LOCK else OPEN

    /** Shows the true state and opens (or first makes) the vault when the phone is unlocked. Safe to call often, from any thread. */
    fun refresh(context: Context) {
        val app = context.applicationContext as? UnoOneApplication ?: return
        if (!queued.compareAndSet(false, true)) return
        scope.launch { lane.withLock { queued.set(false); openNow(app) } }
    }

    /** The phone has just been unlocked: finish an opening that had to wait for it. */
    fun phoneUnlocked(context: Context) { if (wantsOpen) refresh(context) }

    private suspend fun openNow(app: UnoOneApplication) {
        if (VaultConnection.isUnlocked()) {
            mutable.value = mutable.value.copy(checked = true, exists = true, unlocked = true, busy = false)
            return
        }
        val ticket = generation.get()
        mutable.value = mutable.value.copy(busy = true)
        var exists = mutable.value.exists
        try {
            runCatching { app.deleteSharedPreferences("unoone_vault_first_run") } // the old first-run password dialog's flag
            val cipher = cipherFor(app)
            val key = PhoneLockKey(java.io.File(app.noBackupFilesDir, "local-file-vault-key"), cipher, stale = cipher::stale)
            val db = DatabaseProvider.getDatabase(app)
            val outcome = VaultOpening(object : VaultOpening.Env {
                override fun phoneLocked() = keyguard(app)?.isDeviceLocked != false
                override fun vaultExists() = VaultConnection.prepareLocal(app).also { exists = it }
                override fun deleteVaultFolder() = VaultConnection.prepareFresh(app)
                override fun historical() = runBlocking { db.pendingWriteDao().hasHistoricalAuthority() }
                override fun restartOutbox() = db.restartVaultOutbox()
                override fun keystoreWorks() = try { cipher.decrypt(cipher.encrypt(byteArrayOf(1))).contentEquals(byteArrayOf(1)) } catch (_: Exception) { false }
                override fun markReplaced(): Unit = error("Automatic vault replacement is disabled")
                override fun open(vaultExists: Boolean) = key.open(vaultExists,
                    create = { secret -> createBound(app, secret) },
                    unlock = { secret -> VaultConnection.unlock(secret) })
                override fun bindingMissing() = VaultConnection.bindingMissing()
                override fun bind() = VaultConnection.bindLocal()
            }).run()
            when (outcome) {
                VaultOpening.Outcome.WAITING_FOR_PHONE -> { VaultConnection.lock(); wantsOpen = true; show(app, exists, WAITING_FOR_PHONE) }
                VaultOpening.Outcome.KEY_UNUSABLE -> { VaultConnection.lock(); show(app, exists, RECOVERY) }
                VaultOpening.Outcome.OPENED -> { wantsOpen = false; retries = 0; finishOpen(app, ticket) }
            }
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            VaultConnection.lock()
            val transient = VaultOpening.isTransient(e)
            show(app, exists, when {
                generation.get() != ticket -> LOCKED_WITH_PHONE
                e.message?.startsWith("Vault recovery required") == true -> RECOVERY
                !exists && replacedNotice(app) -> REPLACED_NOT_YET
                transient -> NO_MEMORY
                else -> CANNOT_OPEN
            })
            // A passing refusal is tried again a few times by itself, then whenever UnoOne is opened.
            if (transient && generation.get() == ticket && retries < 3) {
                retries++
                scope.launch { delay(30_000L * retries); refresh(app) }
            }
        }
    }

    private fun show(app: Context, exists: Boolean, message: String) {
        mutable.value = State(checked = true, exists = exists, message = message, replacedNotice = replacedNotice(app))
    }

    private fun createBound(app: UnoOneApplication, secret: ByteArray) = runBlocking {
        val db = DatabaseProvider.getDatabase(app)
        // A legacy identity has no durable per-vault outbox namespace. Fail closed:
        // never repoint old links or retire old pending work against this new key.
        db.withTransaction {
            // Hold the mutation boundary through durable binding. Built-in/note/turn
            // backlog minted by v7 is FRESH, not evidence of another key root. v6 IDs,
            // real links and historical tombstones remain quarantined. No payload scan.
            val historical = db.pendingWriteDao().hasHistoricalAuthority()
            VaultConnection.createLocal(secret, historical)
        }
    }

    private suspend fun finishOpen(app: UnoOneApplication, ticket: Long) {
        if (generation.get() != ticket) {
            VaultConnection.lock()
            show(app, true, LOCKED_WITH_PHONE)
            return
        }
        val allowed = VaultConnection.isBridgeAllowed()
        if (allowed) app.vaultMirror.drainBacklog()
        if (generation.get() != ticket || !VaultConnection.isUnlocked()) {
            VaultConnection.lock()
            show(app, true, LOCKED_WITH_PHONE)
            return
        }
        val replaced = replacedNotice(app)
        // Said only from what is true now: how many rows are still waiting to be copied.
        val waiting = if (replaced && allowed) DatabaseProvider.getDatabase(app).pendingWriteDao().getAll().size else 0
        // No legacy/remote hydration here: imported skill JSON must never convey grants.
        mutable.value = State(checked = true, exists = true, unlocked = true, noScreenLock = noScreenLock(app), replacedNotice = replaced,
            message = when {
                !allowed -> PAUSED
                replaced && waiting > 0 -> replacedCopying(waiting)
                replaced -> REPLACED_DONE
                else -> openText(app)
            })
    }

    /** The phone itself locked. This is the only thing that closes the vault. */
    fun phoneLocked() {
        if (!VaultConnection.isUnlocked() && !mutable.value.busy) return
        generation.incrementAndGet() // an opening still in flight sees this and closes what it opened
        val revoked = VaultConnection.revoke() // immediately invalidates outstanding handles
        mutable.value = mutable.value.copy(unlocked = false, message = LOCKED_WITH_PHONE)
        // KDF can hold the connection monitor; never wait for it on the caller's thread.
        scope.launch { VaultConnection.closeRevoked(revoked) }
    }
}
