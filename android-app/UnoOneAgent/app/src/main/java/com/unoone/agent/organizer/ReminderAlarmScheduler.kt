package com.unoone.agent.organizer

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.unoone.agent.background.WakePolicy
import com.unoone.agent.background.WakeQueue
import com.unoone.agent.core.runtime.AgentRuntimeGate
import com.unoone.agent.di.DatabaseProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** One future alarm only. Registration is not a promise of worker start or notification delivery. */
object ReminderAlarmScheduler {
    private const val REQUEST_CODE = 901

    private fun pendingIntent(context: Context): PendingIntent =
        PendingIntent.getBroadcast(
            context, REQUEST_CODE,
            Intent(context, ReminderAlarmReceiver::class.java).setPackage(context.packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    @Synchronized
    fun cancel(context: Context) {
        context.getSystemService(AlarmManager::class.java)?.cancel(pendingIntent(context))
    }

    // Same monitor as pause/cancel: never publish an alarm after a concurrent pause.
    @Synchronized
    internal fun schedule(context: Context, at: Long?) {
        if (at == null || at <= System.currentTimeMillis() || !AgentRuntimeGate.isEnabled() || !ReminderRuntime.optedIn(context)) {
            cancel(context)
            return
        }
        val alarm = checkNotNull(context.getSystemService(AlarmManager::class.java))
        val fire = pendingIntent(context)
        val accepted = WakePolicy.register(exactAllowed(context),
            { alarm.setAlarmClock(AlarmManager.AlarmClockInfo(at, mainEntryIntent(context)), fire) },
            { alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, fire) })
        Log.i("UnoOneReminders", "reminder alarm accepted: $accepted")
    }

    /** Capability only. A denied/failed probe must not suppress the inexact fallback. */
    fun exactAllowed(context: Context): Boolean = try {
        android.os.Build.VERSION.SDK_INT < 31 || context.getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() == true
    } catch (_: RuntimeException) { false }

    /** The alarm-clock affordance opens the app when the user taps the alarm chip. */
    private fun mainEntryIntent(context: Context): PendingIntent =
        context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
            PendingIntent.getActivity(context, REQUEST_CODE, it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        } ?: PendingIntent.getActivity(context, REQUEST_CODE, Intent(),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
}

/** After an app update, a reboot, or when the clock or time zone is changed, the alarm is set again from the saved reminders. */
class ReminderRearmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // 2026-12-22 daily-lane audit item 1: BOOT_COMPLETED added — alarms do not survive reboot.
        if (intent.action !in setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED, Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED)) return
        val app = context.applicationContext
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try { ReminderScheduler.reconcile(app, DatabaseProvider.getDatabase(app).localReminderDao()) }
            catch (_: Exception) { } // the 15-minute reconcile is the net
            try { com.unoone.agent.life.SelfDigestWorker.schedule(app) } catch (_: Exception) { }
            try { com.unoone.agent.background.AgentTaskScheduler.rearm(app) } catch (_: Exception) { }
            finally { pending.finish() }
        }
    }
}

/** Fired by the exact alarm. The worker keeps ALL honesty logic; this only wakes it. */
class ReminderAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val appContext = context.applicationContext
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                WakeQueue.REMINDER.signal(appContext)
            } catch (_: Exception) {
                // The 15-minute periodic reconcile is the net for this wake being lost.
            } finally {
                pending.finish()
            }
        }
    }
}
