package com.unoone.agent.life

import android.app.KeyguardManager
import android.content.Context
import android.os.PowerManager
import androidx.work.*
import com.unoone.agent.core.model.Result as ActionResult
import com.unoone.agent.core.model.RiskLevel
import com.unoone.agent.core.runtime.GlobalTaskCancellation
import com.unoone.agent.core.util.InputSanitizer
import com.unoone.agent.di.DatabaseProvider
import com.unoone.agent.organizer.ReminderRuntime
import com.unoone.agent.phonecontrol.PhoneControl
import com.unoone.agent.safety.AuditLogger
import com.unoone.agent.safety.OwnerAutonomy
import com.unoone.agent.safety.SelfSendLane
import com.unoone.agent.storage.entity.LocalReminderEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/** Optional copy of a committed phone notification. No title or number in WorkManager. */
class DueReminderWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    companion object {
        const val LABEL = "Send each due reminder to my WhatsApp"
        const val DISCLOSURE = "Opens WhatsApp to send the exact reminder title to your verified self-chat. Keep your phone unlocked. If sending is blocked, the phone reminder still works. Check WhatsApp for delivery."
        private const val MAX_DELAY = 10 * 60_000L
        internal fun name(id: String, revision: Long) = "unoone_due_copy_${id}_$revision"

        internal fun matches(row: LocalReminderEntity?, revision: Long, posted: Long, now: Long): Boolean =
            row != null && row.revision == revision && posted > 0 && row.notifiedAt == posted &&
                now >= posted && now - posted <= MAX_DELAY &&
                (row.state == "NOTIFIED" || (row.state == "READY" && row.recurrence != "NONE" && row.dueAt > now)) &&
                row.title.isNotBlank() && !LivingMemory.isSecret(row.title) &&
                InputSanitizer.sanitize(row.title) == row.title

        fun schedule(context: Context, row: LocalReminderEntity, posted: Long, generation: Long) {
            val consent = OwnerAutonomy.dueConsent(context) ?: return
            if (!ReminderRuntime.canRun(context, generation)) return
            val revision = row.revision + 1
            val request = OneTimeWorkRequestBuilder<DueReminderWorker>()
                .setInputData(workDataOf("id" to row.id, "revision" to revision, "posted" to posted,
                    "grant" to consent, "stop" to generation, "delivery" to ReminderRuntime.captureDeliveryGeneration()))
                .setBackoffCriteria(BackoffPolicy.LINEAR, 30, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(name(row.id, revision), ExistingWorkPolicy.KEEP, request)
        }
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val app = applicationContext
        fun done(status: String): Result {
            AuditLogger.log("due_reminder", RiskLevel.CONFIRM, status, "")
            return Result.success()
        }
        try {
            val consent = inputData.getString("grant") ?: return@withContext Result.failure()
            val id = inputData.getString("id") ?: return@withContext Result.failure()
            val revision = inputData.getLong("revision", -1)
            val posted = inputData.getLong("posted", -1)
            val stop = inputData.getLong("stop", -1)
            val delivery = inputData.getLong("delivery", -1)
            val number = OwnerAutonomy.selfNumber(app)
            fun approved() = !isStopped && GlobalTaskCancellation.generation == stop &&
                ReminderRuntime.captureDeliveryGeneration() == delivery && ReminderRuntime.canRun(app, stop) &&
                OwnerAutonomy.dueConsent(app) == consent && SelfSendLane.authorizedRecipient(app, number)
            fun unlocked() = app.getSystemService(PowerManager::class.java).isInteractive &&
                !app.getSystemService(KeyguardManager::class.java).isKeyguardLocked
            if (!approved()) return@withContext done("consent_changed_or_stopped")
            val dao = DatabaseProvider.getDatabase(app).localReminderDao()
            val row = dao.get(id) ?: return@withContext done("removed")
            if (!matches(row, revision, posted, System.currentTimeMillis())) return@withContext done("stale_or_private")
            // Only retry *before* opening the draft. After that boundary a click is uncertain.
            fun waitForPhone() = if (runAttemptCount < 5) Result.retry() else done("phone_unavailable")
            if (!unlocked() || !SelfSendLane.allowed(app, number)) return@withContext waitForPhone()
            val result = SelfSendLane.send(app, PhoneControl(app), number, row.title, stop,
                consentCurrent = { approved() && unlocked() },
                occurrenceCurrent = { matches(dao.get(id), revision, posted, System.currentTimeMillis()) })
            when (result) {
                is ActionResult.Success -> done("self_whatsapp_send_pressed")
                is ActionResult.Error -> if (result.message == SelfSendLane.BUSY) waitForPhone()
                    else done("self_whatsapp_unconfirmed")
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { done("self_whatsapp_unavailable") }
    }
}
