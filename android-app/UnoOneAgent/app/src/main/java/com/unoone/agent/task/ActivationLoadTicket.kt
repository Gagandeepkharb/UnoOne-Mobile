package com.unoone.agent.task

import com.unoone.agent.core.model.BrainModelSpec
import com.unoone.agent.core.runtime.AgentRuntimeGate
import com.unoone.agent.core.runtime.GlobalTaskCancellation
import com.unoone.agent.core.task.ProcessTaskResources
import com.unoone.agent.core.task.TaskResourceArbiter
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** One candidate allocation, not a policy bypass. Fresh ACTIVATION admission is still mandatory.
 * Not serializable, not a Boolean, and cannot be inherited by another coroutine or reused for
 * rollback/recovery/a different path. Only the staged native port requests this capability.
 */
internal class ActivationLoadTicket private constructor(
    private val path: String,
    private val spec: BrainModelSpec,
    private val lease: TaskResourceArbiter.Lease,
    private val job: Job,
    private val generation: Long,
    private val selectionCheck: () -> Unit
) {
    private var consumed = false
    suspend fun consume(modelPath: String, requested: BrainModelSpec) {
        check(!consumed) { "Activation load ticket already consumed" }
        checkCurrent(modelPath, requested)
        consumed = true
    }
    suspend fun checkCurrent(modelPath: String, requested: BrainModelSpec) {
        val ctx = currentCoroutineContext()
        ctx.ensureActive()
        check(ctx[Job] === job && ProcessTaskResources.model.currentLease() === lease) {
            "Activation load requires exact transaction Job/lease"
        }
        check(path == modelPath && spec == requested) { "Activation candidate identity changed" }
        check(AgentRuntimeGate.isEnabled() && generation == GlobalTaskCancellation.generation) {
            "Activation load revoked"
        }
        lease.checkActive()
        selectionCheck()
    }
    /** Synchronous recheck at the allocator, under the ORIGINAL consumed transaction authority.
     * This never captures/rebinds a Job and cannot authorize an independent allocation. */
    fun checkAllocationCurrent(modelPath: String, requested: BrainModelSpec) {
        check(consumed && path == modelPath && spec == requested)
        job.ensureActive(); lease.checkActive()
        check(AgentRuntimeGate.isEnabled() && generation == GlobalTaskCancellation.generation)
        selectionCheck()
    }
    companion object {
        suspend fun capture(path: String, spec: BrainModelSpec, generation: Long,
            selectionCheck: () -> Unit): ActivationLoadTicket {
            val lease = requireNotNull(ProcessTaskResources.model.currentLease()) {
                "Activation requires an enclosing transaction lease"
            }
            return ActivationLoadTicket(path, spec, lease, requireNotNull(currentCoroutineContext()[Job]),
                generation, selectionCheck).also { it.checkCurrent(path, spec) }
        }
    }
}
