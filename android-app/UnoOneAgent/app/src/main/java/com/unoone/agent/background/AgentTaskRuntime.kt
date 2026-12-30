package com.unoone.agent.background

import com.unoone.agent.core.task.TaskOutcome
import com.unoone.agent.core.task.TaskReason
import com.unoone.agent.core.runtime.AgentRuntimeGate
import com.unoone.agent.core.runtime.GlobalTaskCancellation
import com.unoone.agent.storage.dao.AgentTaskDao
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * The receipt of one scheduled background run: what the run ACTUALLY produced, never an
 * assumption. [status] is a real [TaskOutcome] name — every scheduled run is honest by
 * construction, because it reports the same coordinator verdict an interactive command gets.
 */
data class ScheduledRunReceipt(
    val status: String,
    val reason: String,
    val summary: String,
)

/** Execution seam: wired to the real orchestrator by the application, stubbed in tests. */
object AgentTaskRuntime {
    @Volatile
    var executor: (suspend (String, Long) -> ScheduledRunReceipt)? = null

    /**
     * True when the command now being carried out is a scheduled run with nobody at the screen.
     * It is read from the running command itself (the marker the task coordinator puts on every
     * background task), so a command the owner types while a scheduled run is in progress is
     * never mistaken for one. Lanes use it to refuse what needs a person: opening another app,
     * asking for a permission, saving or stopping a standing order.
     */
    suspend fun isUnattended(): Boolean =
        currentCoroutineContext()[com.unoone.agent.task.NativeCommandAuthority]?.background == true

    /** Told what each finished run produced, so the owner can be shown it. Never affects the run. */
    @Volatile
    var onResult: ((com.unoone.agent.storage.entity.ScheduledTaskEntity, ScheduledRunReceipt) -> Unit)? = null
}

/**
 * The autonomous-loop core: due user-authored tasks → same verified orchestrator lanes as an
 * interactive command → receipts. The attempt marker is written BEFORE executing (so a killed
 * run is never invisible), and the receipt is written only from what the run produced.
 */
object AgentTaskRunner {
    const val MAX_TASKS_PER_CYCLE = 3
    const val INTERRUPTED_GRACE_MS = 30L * 60_000
    const val CUT_SHORT = "The run was cut short before it finished."

    suspend fun runDue(
        dao: AgentTaskDao,
        now: Long,
        executor: (suspend (String, Long) -> ScheduledRunReceipt)?,
    ): Int {
        val generation = GlobalTaskCancellation.generation
        if (!AgentRuntimeGate.isEnabled()) return 0
        recover(dao, now)
        return runPrepared(dao, now, generation, executor)
    }

    // Idempotent even if the process died between the sweep and either repair.
    internal suspend fun recover(dao: AgentTaskDao, now: Long) {
        dao.sweepInterrupted(now - INTERRUPTED_GRACE_MS)
        dao.disableInterruptedOneShots()
        dao.resumeInterruptedRepeating()
    }

    internal suspend fun runPrepared(
        dao: AgentTaskDao,
        now: Long,
        generation: Long,
        executor: (suspend (String, Long) -> ScheduledRunReceipt)?,
    ): Int {
        fun allowed() = AgentRuntimeGate.isEnabled() && GlobalTaskCancellation.generation == generation
        if (!allowed()) return 0
        val due = dao.dueTasks(now, MAX_TASKS_PER_CYCLE)
        var ran = 0
        // Each task is claimed at the time it really starts, not at the time the cycle began: a
        // task waiting behind a long one must not be given a "next run" that is already past.
        val began = System.nanoTime()
        fun clock() = now + (System.nanoTime() - began) / 1_000_000
        for (task in due) {
            currentCoroutineContext().ensureActive()
            if (!allowed()) break
            // Room's conditional UPDATE is the claim. A stale due-list or another worker
            // cannot obtain the same IN_FLIGHT row, including a crashed one-shot.
            val at = clock()
            // Do not lose the CAS result to cancellation after Room commits. Only the
            // database boundaries are shielded; dispatch stays in the caller's job.
            if (withContext(NonCancellable) { dao.markAttempt(task.id, at) } != 1) continue
            if (!allowed()) {
                withContext(NonCancellable) {
                    dao.completeClaim(task.id, at, TaskOutcome.CANCELLED.name,
                        "STOP: cycle revoked before dispatch; nothing executed")
                }
                currentCoroutineContext().ensureActive()
                break
            }
            val receipt = try {
                currentCoroutineContext().ensureActive()
                executor?.invoke(task.instruction, generation)
            } catch (cancelled: CancellationException) {
                // A side effect may already have happened. Never retry this slot.
                try {
                    withContext(NonCancellable) {
                        if (task.intervalMillis > 0) {
                            dao.completeClaim(task.id, at, TaskOutcome.FAILED.name,
                                "$CUT_SHORT It runs again at its next time.")
                        } else {
                            dao.completeClaim(task.id, at, "INTERRUPTED",
                                "$CUT_SHORT The outcome is unknown. Check before re-enabling this task.")
                        }
                    }
                } catch (failure: Exception) {
                    // If Room is unavailable the durable IN_FLIGHT marker still fences replay.
                    if (failure !== cancelled) cancelled.addSuppressed(failure)
                }
                throw cancelled
            } catch (e: Exception) {
                // One task that throws must not leave itself marked "running" or stop the tasks after it.
                ScheduledRunReceipt(TaskOutcome.FAILED.name, TaskReason.NONE.name, "UnoOne hit an error while running this (${e.javaClass.simpleName}).")
            } ?: ScheduledRunReceipt(TaskOutcome.NEEDS_USER.name, TaskReason.NONE.name,
                    "No agent runtime is attached to this run; nothing was executed.")
            val completed = withContext(NonCancellable) {
                dao.completeClaim(task.id, at, receipt.status, "${receipt.reason}: ${receipt.summary}")
            }
            currentCoroutineContext().ensureActive()
            if (completed != 1) {
                if (receipt.status == TaskOutcome.CANCELLED.name) break
                continue
            }
            if (receipt.status != TaskOutcome.CANCELLED.name) {
                try { AgentTaskRuntime.onResult?.invoke(task, receipt) } catch (_: Exception) { }
            }
            ran++
            if (!allowed() || receipt.status == TaskOutcome.CANCELLED.name) break
        }
        return ran
    }
}
