package com.unoone.agent.background

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.unoone.agent.core.runtime.AgentRuntimeGate
import com.unoone.agent.organizer.ReminderDeliveryWorker
import com.unoone.agent.organizer.ReminderRuntime
import com.unoone.agent.organizer.ReminderScheduler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/** The replaceable timer has NO execution authority. Timer, alarm and recovery all converge
 * on a single serial work chain per lane. Calls block for enqueue acknowledgement on IO only.
 */
internal enum class WakeQueue(private val chain: String, private val tag: String) {
    TASK("unoone-agent-task-ready", AgentTaskWorker.UNIQUE_NAME),
    REMINDER("unoone-reminder-alarm-shot", ReminderScheduler.TAG);

    private val timer get() = "$chain-timer"
    private fun enabled(context: Context) = AgentRuntimeGate.isEnabled() &&
        (this != REMINDER || ReminderRuntime.optedIn(context))

    fun plan(context: Context, at: Long?) {
        val wm = WorkManager.getInstance(context)
        val now = System.currentTimeMillis()
        if (at == null || at <= now || !enabled(context)) {
            if (at != null && at <= now) signal(context)
            wm.cancelUniqueWork(timer).result.get()
            return
        }
        val request = OneTimeWorkRequestBuilder<WakeTimerWorker>()
            .setInputData(workDataOf(WakeTimerWorker.LANE to this.name))
            .setInitialDelay(at - now, TimeUnit.MILLISECONDS).addTag(tag).build()
        wm.enqueueUniqueWork(timer, ExistingWorkPolicy.REPLACE, request).result.get()
    }

    @Synchronized
    fun signal(context: Context) {
        if (!enabled(context)) return
        val wm = WorkManager.getInstance(context)
        val states = wm.getWorkInfosForUniqueWork(chain).get().map { it.state }
        val policy = when (WakePolicy.signal(WorkInfo.State.RUNNING in states,
                WorkInfo.State.ENQUEUED in states || WorkInfo.State.BLOCKED in states)) {
            WakePolicy.Signal.COALESCED -> return
            WakePolicy.Signal.KEEP -> ExistingWorkPolicy.KEEP
            WakePolicy.Signal.FOLLOW -> ExistingWorkPolicy.APPEND_OR_REPLACE
        }
        val request = when (this) {
            TASK -> OneTimeWorkRequestBuilder<AgentTaskWorker>().apply {
                // Before S expedited work needs a foreground notification even before doWork's checks.
                if (android.os.Build.VERSION.SDK_INT >= 31) setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            }
            REMINDER -> OneTimeWorkRequestBuilder<ReminderDeliveryWorker>().apply {
                if (android.os.Build.VERSION.SDK_INT >= 31) setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            }
        }.addTag(tag).build()
        if (enabled(context)) wm.enqueueUniqueWork(chain, policy, request).result.get()
    }
}

class WakeTimerWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val lane = WakeQueue.entries.firstOrNull { it.name == inputData.getString(LANE) }
            ?: return@withContext Result.failure()
        try {
            lane.signal(applicationContext)
            Result.success()
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { Result.retry() }
    }
    companion object { const val LANE = "wake_lane" }
}
