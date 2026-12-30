package com.unoone.agent.vaultbridge

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Closes the vault when the phone itself locks, and finishes a waiting opening when it is unlocked.
 * Many phones lock a little after the screen goes dark (or much later, with "keep unlocked" features),
 * so the lock is looked for when the screen goes off, for as long as it stays off, and again when the
 * screen comes back on.
 */
object PhoneLockWatcher {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var waiting: Job? = null
    @Volatile private var started = false

    fun start(context: Context) {
        if (started) return
        started = true
        val app = context.applicationContext
        val keyguard = app.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager ?: return
        fun closeIfLocked(): Boolean = (keyguard.isDeviceLocked).also { if (it) LocalVaultSetup.phoneLocked() }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                waiting?.cancel()
                if (intent?.action == Intent.ACTION_USER_PRESENT) { LocalVaultSetup.phoneUnlocked(app); return }
                if (closeIfLocked() || intent?.action != Intent.ACTION_SCREEN_OFF) return
                waiting = scope.launch {
                    var step = 0
                    while (true) { delay(waitMs(step++)); if (closeIfLocked()) return@launch }
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_USER_PRESENT)
        }
        try { ContextCompat.registerReceiver(app, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED) }
        catch (_: Exception) { started = false; Log.w("UnoOneVault", "Phone-lock watcher could not start") }
    }

    /** Every 15 seconds for the first half hour (the longest "lock after" delay), then every 5 minutes while the screen stays off. */
    fun waitMs(step: Int): Long = if (step < 124) 15_000L else 300_000L
}
