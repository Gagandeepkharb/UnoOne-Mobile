package com.unoone.agent.task

import com.unoone.agent.core.runtime.GlobalTaskCancellation
import com.unoone.agent.core.workflow.WorkflowCorrelation
import kotlinx.coroutines.ThreadContextElement
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import java.util.UUID

/** Captured by native ingress BEFORE queueing. The thread-local is coroutine-scoped, never UI state.
 * An unwired capture is not an invented conversation: adoption is resolved once, then an empty
 * store falls back to the actual task/session id when the worker receives it. Copies preserve
 * both request identity and the original Stop generation.
 */
internal class NativeCommandIngress private constructor(
    private val threadId: String?,
    val adoptionResolved: Boolean,
    val requestId: String,
    val stopGeneration: Long,
) : ThreadContextElement<NativeCommandIngress?>, AbstractCoroutineContextElement(Key) {
    constructor(correlation: WorkflowCorrelation, stopGeneration: Long = GlobalTaskCancellation.generation) :
        this(correlation.conversationId, true, correlation.requestId, stopGeneration)

    val correlation: WorkflowCorrelation
        get() = WorkflowCorrelation(checkNotNull(threadId) { "Conversation must be resolved before handoff" }, requestId)

    fun withAdoptedThread(threadId: String?): NativeCommandIngress =
        if (adoptionResolved) this else NativeCommandIngress(threadId?.takeIf { it.isNotBlank() }, true, requestId, stopGeneration)

    fun forExecution(sessionId: String): NativeCommandIngress {
        check(adoptionResolved) { "Thread adoption must be attempted before execution" }
        return if (threadId != null) this else NativeCommandIngress(sessionId, true, requestId, stopGeneration)
    }

    companion object Key : CoroutineContext.Key<NativeCommandIngress> {
        private val bound = ThreadLocal<NativeCommandIngress?>()
        fun current(): NativeCommandIngress? = bound.get()
        fun capture(threadId: String?): NativeCommandIngress {
            val explicit = threadId?.takeIf { it.isNotBlank() }
            return NativeCommandIngress(explicit, explicit != null, UUID.randomUUID().toString(), GlobalTaskCancellation.generation)
        }
    }
    override fun updateThreadContext(context: CoroutineContext): NativeCommandIngress? =
        bound.get().also { bound.set(this) }
    override fun restoreThreadContext(context: CoroutineContext, oldState: NativeCommandIngress?) { bound.set(oldState) }
}
