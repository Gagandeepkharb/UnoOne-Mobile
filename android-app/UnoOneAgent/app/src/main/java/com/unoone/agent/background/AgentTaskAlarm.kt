package com.unoone.agent.background

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.unoone.agent.core.runtime.AgentRuntimeGate
import com.unoone.agent.organizer.ReminderAlarmScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Quiet Android wake; the WorkManager timer remains the independent fallback. */
object AgentTaskAlarm {
    private const val TAG = "UnoOneOrders"
    private const val REQUEST_CODE = 902
    private fun pendingIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, REQUEST_CODE, Intent(context, AgentTaskAlarmReceiver::class.java).setPackage(context.packageName),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    /** One alarm at [at]; none when nothing is due later. Caller passes null when already due. */
    fun arm(context: Context, at: Long?) {
        try {
            val alarm = context.getSystemService(AlarmManager::class.java) ?: return
            val fire = pendingIntent(context)
            if (at == null || !AgentRuntimeGate.isEnabled()) {
                alarm.cancel(fire)
                return
            }
            // Identical PendingIntent replaces the previous registration; never cancel before setting.
            val accepted = WakePolicy.register(ReminderAlarmScheduler.exactAllowed(context),
                { alarm.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, fire) },
                { alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, fire) })
            Log.i(TAG, "task alarm accepted: $accepted")
        } catch (e: Exception) {
            Log.w(TAG, "alarm not set: ${e.javaClass.simpleName}")
        }
    }
}

/** Fired by the alarm. It only starts the worker; the worker keeps every check and writes the receipt. */
class AgentTaskAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val pending = goAsync()
        // Keeps the phone awake for the moment between this alarm and the worker starting. It lets go by itself.
        try {
            (app.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager)
                .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "unoone:standing-order").acquire(30_000L)
        } catch (_: Exception) { }
        CoroutineScope(Dispatchers.IO).launch {
            try { if (AgentRuntimeGate.isEnabled()) WakeQueue.TASK.signal(app) }
            catch (e: Exception) { Log.w("UnoOneOrders", "alarm fired but run not started: ${e.javaClass.simpleName}") }
            finally { pending.finish() }
        }
    }
}
