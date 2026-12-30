package com.unoone.agent.task

import com.unoone.agent.core.model.RiskLevel
import com.unoone.agent.core.task.*
import com.unoone.agent.safety.SecurityDecision
import com.unoone.agent.safety.SecurityLevel
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

/** Real coordinator execution and its cancellation lock, not a scheduled executor stub. */
@OptIn(ExperimentalCoroutinesApi::class)
class NativeCommandOwnershipTest {
    @Test fun cancellingQueuedWaiterSynchronouslyRevokesAcceptedId() = runTest {
        val kind = WorkerKind("owned-command")
        val occupied = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var effects = 0
        val coordinator = TaskCoordinator(listOf(WorkerRegistration(kind, WorkerLane.INTERACTIVE, NativeTaskWorker { ctx ->
            if (ctx.instruction == "occupy") { occupied.complete(Unit); release.await() }
            else { ctx.beforeAction(TaskCapability.LOCAL_WRITE); effects++ }
            WorkerResult.Finished(TaskResult(TaskOutcome.ACTION_VERIFIED))
        })), backgroundScope)
        fun request(key: String) = TaskRequest(RequestId(key), kind, key,
            TaskScope(setOf(TaskCapability.LOCAL_WRITE)), coordinator.captureGeneration())
        try {
            coordinator.submit(request("occupy"))
            runCurrent(); occupied.await()
            lateinit var authority: NativeCommandAuthority
            val accepted = CompletableDeferred<TaskId>()
            val waiter = launch {
                authority = NativeCommandAuthority(true, currentCoroutineContext()[Job])
                val id = (coordinator.submit(request("scheduled")) { authority.isActive } as Admission.Accepted).taskId
                accepted.complete(id)
                authority.bind(id) { coordinator.cancel(it) }
                try { coordinator.await(id) } finally { coordinator.cancel(id); authority.close() }
            }
            runCurrent()
            val id = accepted.await()
            assertEquals(TaskState.QUEUED, coordinator.tasks.value.single { it.id == id }.state)
            waiter.cancel() // inspect immediately, before scheduling the waiter's finally
            assertFalse(authority.isActive)
            assertEquals(TaskState.CANCELLED, coordinator.tasks.value.single { it.id == id }.state)
            assertTrue(authority.background) // cancellation never turns scheduled work into foreground
            release.complete(Unit); runCurrent(); waiter.join()
            assertEquals(0, effects)
            assertEquals(TaskOutcome.CANCELLED, coordinator.await(id).outcome)
        } finally { coordinator.close() }
    }

    @Test fun cancelledRunningOwnerCannotReachNativeEffectOrForegroundConfirmation() = runTest {
        val kind = WorkerKind("owned-command")
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        // Use a real waiter owner below; worker deliberately ignores coroutine cancellation at a barrier.
        lateinit var owned: NativeCommandAuthority
        var effects = 0
        var foregroundConfirmations = 0
        var backgroundRefusals = 0
        val coordinator = TaskCoordinator(listOf(WorkerRegistration(kind, WorkerLane.INTERACTIVE, NativeTaskWorker { ctx ->
            withContext(NonCancellable + owned) {
                entered.complete(Unit); release.await()
                val provenance = currentCoroutineContext()[NativeCommandAuthority]!!
                when (SecurityLevel.OFF.decision(RiskLevel.CONFIRM, provenance.background)) {
                    SecurityDecision.CONFIRM -> foregroundConfirmations++
                    SecurityDecision.FOREGROUND_REVIEW -> backgroundRefusals++
                    else -> Unit
                }
                ctx.beforeAction(TaskCapability.LOCAL_WRITE)
                effects++
            }
            WorkerResult.Finished(TaskResult(TaskOutcome.ACTION_VERIFIED))
        })), backgroundScope)
        try {
            val accepted = CompletableDeferred<TaskId>()
            val waiter = launch {
                owned = NativeCommandAuthority(true, currentCoroutineContext()[Job])
                val id = (coordinator.submit(TaskRequest(RequestId("scheduled"), kind, "scheduled",
                    TaskScope(setOf(TaskCapability.LOCAL_WRITE)), coordinator.captureGeneration())) { owned.isActive } as Admission.Accepted).taskId
                accepted.complete(id)
                owned.bind(id) { coordinator.cancel(it) }
                try { coordinator.await(id) } finally { coordinator.cancel(id); owned.close() }
            }
            runCurrent(); entered.await()
            val id = accepted.await()
            waiter.cancel(); release.complete(Unit); runCurrent(); waiter.join()
            assertEquals(0, effects)
            assertEquals(0, foregroundConfirmations)
            assertEquals(1, backgroundRefusals)
            assertEquals(TaskOutcome.CANCELLED, coordinator.await(id).outcome)
        } finally { coordinator.close() }
    }

    @Test fun ownerCancelledDuringPreparationCannotAdmitWithFreshCoordinatorGeneration() = runTest {
        val owner = Job()
        val authority = NativeCommandAuthority(true, owner)
        val kind = WorkerKind("owned-command")
        val coordinator = TaskCoordinator(listOf(WorkerRegistration(kind, WorkerLane.INTERACTIVE,
            NativeTaskWorker { error("Revoked preparation must not execute") })), backgroundScope)
        try {
            owner.cancel()
            val result = coordinator.submit(TaskRequest(RequestId("late"), kind, "late", TaskScope(),
                coordinator.captureGeneration())) { authority.isActive }
            assertTrue(result is Admission.Rejected)
            runCurrent()
            assertTrue(coordinator.tasks.value.isEmpty())
        } finally { coordinator.close(); authority.close() }
    }

    @Test fun cancellationBeforeAcceptedIdBindingStillRevokesAndRejectsEffects() = runTest {
        val owner = Job()
        val authority = NativeCommandAuthority(true, owner)
        var effects = 0
        val kind = WorkerKind("owned-command")
        val coordinator = TaskCoordinator(listOf(WorkerRegistration(kind, WorkerLane.INTERACTIVE,
            NativeTaskWorker { ctx ->
                ctx.beforeAction(TaskCapability.LOCAL_WRITE); effects++
                WorkerResult.Finished(TaskResult(TaskOutcome.ACTION_VERIFIED))
            })), backgroundScope)
        try {
            val accepted = coordinator.submit(TaskRequest(RequestId("pre-bind"), kind, "queued",
                TaskScope(setOf(TaskCapability.LOCAL_WRITE)), coordinator.captureGeneration())) { authority.isActive }
                as Admission.Accepted
            owner.cancel() // accepted, but submitPreparedCommand has not bound/returned its ID yet
            authority.bind(accepted.taskId) { coordinator.cancel(it) }
            assertEquals(TaskState.CANCELLING, coordinator.tasks.value.single().state)
            runCurrent()
            assertEquals(0, effects)
            assertEquals(TaskOutcome.CANCELLED, coordinator.await(accepted.taskId).outcome)
            assertTrue(authority.background)
        } finally { coordinator.close(); authority.close() }
    }

}
