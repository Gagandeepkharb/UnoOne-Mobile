package com.unoone.agent.life

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** The two things the phone itself can tell the Keeper without any permission: the charger, and an unlock. */
object KeeperSignals {
    @Volatile private var started = false

    fun start(context: Context, scope: CoroutineScope, keeper: KeeperService) {
        if (started) return
        started = true
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                val action = intent?.action ?: return
                scope.launch(Dispatchers.IO) {
                    if (action == Intent.ACTION_POWER_CONNECTED) keeper.onCharging() else if (action == Intent.ACTION_USER_PRESENT) keeper.onUnlock()
                }
            }
        }
        val filter = IntentFilter().apply { addAction(Intent.ACTION_POWER_CONNECTED); addAction(Intent.ACTION_USER_PRESENT) }
        try { ContextCompat.registerReceiver(context.applicationContext, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED) }
        catch (_: Exception) { started = false; Log.w("UnoOneKeeper", "Charger and unlock signals unavailable") }
    }
}
