package com.unoone.agent.notifications

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.unoone.agent.di.DatabaseProvider
import com.unoone.agent.storage.entity.NotificationEventEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.CancellationException
import androidx.room.withTransaction
import com.unoone.agent.core.runtime.AgentRuntimeGate
import com.unoone.agent.core.runtime.GlobalTaskCancellation
import com.unoone.agent.core.util.Logger

/**
 * Read-only notification intake (user grants notification-listener access in system settings).
 * Captures the posted package + title + text into the bounded encrypted store so planned runs
 * and recall KNOW what arrived. This service cannot and will not reply, dismiss, or act on any
 * notification — acting stays a user lane by design.
 */
class UnoNotificationListenerService : NotificationListenerService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private data class Pending(val event: NotificationEventEntity, val key: String, val generation: Long)
    private val pending = Channel<Pending>(32) // burst overload drops new events, never queues unbounded work
    private val dedup = NotificationDedupPolicy()
    private var lastFailureLog = Long.MIN_VALUE

    override fun onCreate() {
        super.onCreate()
        scope.launch {
            for (item in pending) {
                if (!AgentRuntimeGate.isEnabled() || item.generation != GlobalTaskCancellation.generation) continue
                try {
                    val now = System.currentTimeMillis()
                    if (dedup.isDuplicate(item.key, item.event.title, item.event.text, now)) continue
                    val db = DatabaseProvider.getDatabase(applicationContext)
                    var stored = false
                    db.withTransaction {
                        if (AgentRuntimeGate.isEnabled() && item.generation == GlobalTaskCancellation.generation) {
                            val dao = db.notificationEventDao()
                            dao.insert(item.event)
                            dao.retainNewest(RETAIN)
                            stored = true
                        }
                    }
                    if (stored) dedup.record(item.key, item.event.title, item.event.text, now)
                    // The Keeper: a waiting reminder ("when Rahul messages…") fires, a paid bill closes its reminder.
                    if (stored) (applicationContext as? com.unoone.agent.UnoOneApplication)?.keeper
                        ?.onSignal(item.event.packageName, item.event.title, item.event.text, item.event.postedAt)
                    // Message cards (off by default): one bounded card when a person asks something.
                    if (stored && MessageCards.isOn(applicationContext)) {
                        val quiet = runCatching {
                            com.unoone.agent.assistant.AssistantPrefs.decode(db.assistantRuntimeDao().get()?.prefsJson)
                                .isQuietHour(com.unoone.agent.assistant.AssistantSweepEngine.currentMinuteOfDay(now))
                        }.getOrDefault(false)
                        MessageCards.maybePost(applicationContext, item.event.packageName, item.event.title, item.event.text, item.event.postedAt, quiet)
                    }
                } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) {
                    // Recovery/IO failure is contained; no notification title/body/error payload logged.
                    val now = System.currentTimeMillis()
                    if (lastFailureLog == Long.MIN_VALUE || now - lastFailureLog >= 60_000) {
                        lastFailureLog = now
                        Logger.w("Notification capture unavailable; event dropped without replay")
                    }
                }
            }
        }
    }
    override fun onDestroy() { pending.close(); scope.cancel(); super.onDestroy() }

    /**
     * 2026-11-16 (the one-hour promise): when access is granted — or the listener is re-bound
     * after a reinstall or a process kill — the notifications ALREADY in the shade are read
     * once, through the exact same path as a new arrival (same redaction, same de-duplication,
     * same bounded store). Before this, UnoOne only ever knew what arrived after it started
     * listening, so a freshly set-up phone knew nothing about the bills and messages sitting
     * right there in the shade.
     */
    override fun onListenerConnected() {
        super.onListenerConnected()
        if (!AgentRuntimeGate.isEnabled()) return
        val active = runCatching { activeNotifications }.getOrNull() ?: return
        // Oldest first, so the store's row order follows real arrival order. The backfill WAITS
        // for room in the queue (a live arrival never waits and may be dropped under a burst).
        // Ongoing notifications (music, navigation, downloads) are not messages and are skipped.
        val backlog = active.filter { !it.isOngoing }.sortedBy { it.postTime }.mapNotNull { toPending(it) }
        if (backlog.isEmpty()) return
        scope.launch {
            // The listener rebinds often (and after every process restart). Whatever is already
            // stored is not stored again, so a rebind cannot push real history out of the window.
            val stored = runCatching { DatabaseProvider.getDatabase(applicationContext).notificationEventDao().recent(RETAIN) }
                .getOrNull()?.map { BackfillKey.of(it.packageName, it.postedAt, it.title, it.text) }?.toSet() ?: return@launch
            backlog.filter { BackfillKey.of(it.event.packageName, it.event.postedAt, it.event.title, it.event.text) !in stored }
                .forEach { runCatching { pending.send(it) } }
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        toPending(sbn)?.let { pending.trySend(it) }
    }

    /** Extract → redact → package one notification; null when it must not be captured. */
    private fun toPending(sbn: StatusBarNotification): Pending? {
        if (!AgentRuntimeGate.isEnabled() || sbn.packageName == packageName) return null
        // Per-app access is enforced here, before anything is read or stored.
        if (!AppGrantPolicy.mayCapture(sbn.packageName, AppGrantPolicy.chosen(applicationContext))) return null
        return try {
            val generation = GlobalTaskCancellation.generation
            val extras = sbn.notification?.extras ?: return null
            // Round 1 (2026-11-16): MessagingStyle/InboxStyle fallback, then redaction BEFORE
            // anything is queued or stored (one-time codes and account/card identifiers masked).
            val extracted = NotificationTextExtractor.extract(extras,
                isGroupSummary = (sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0)
            if (extracted.title.isBlank() && extracted.text.isBlank()) return null
            val label = runCatching {
                packageManager.getApplicationLabel(packageManager.getApplicationInfo(sbn.packageName, 0)).toString()
            }.getOrDefault("")
            val redacted = NotificationRedaction.redact(sbn.packageName, label, extracted.title, extracted.text)
            if (!AgentRuntimeGate.isEnabled() || generation != GlobalTaskCancellation.generation) return null
            Pending(NotificationEventEntity(
                packageName = sbn.packageName, title = redacted.title, text = redacted.text,
                postedAt = sbn.postTime, receivedAt = System.currentTimeMillis(),
            ), sbn.key.take(1024), generation)
        } catch (_: RuntimeException) {
            // Malformed third-party extras must not crash the system-bound listener.
            null
        }
    }

    companion object {
        const val RETAIN = 200
    }
}

/** Identity of one captured notification, for the connect-time backfill. Pure. */
object BackfillKey {
    fun of(packageName: String, postedAt: Long, title: String, text: String): String = "$packageName|$postedAt|${title.hashCode()}|${text.hashCode()}"
}

/** Grant-state honesty: the UI shows the REAL system state, never an assumption of access. */
object NotificationIntake {
    fun isGranted(context: Context): Boolean {
        val flat = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
            ?: return false
        val wanted = ComponentName(context, UnoNotificationListenerService::class.java)
        return flat.split(":").any { ComponentName.unflattenFromString(it) == wanted }
    }

    fun openGrantSettings(context: Context) {
        context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}