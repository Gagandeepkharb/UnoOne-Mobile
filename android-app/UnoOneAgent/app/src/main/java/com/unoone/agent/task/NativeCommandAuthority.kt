package com.unoone.agent.task

import com.unoone.agent.core.task.TaskId
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Immutable native provenance, captured before preparation/admission. Never model-controlled.
 * The coordinator rechecks owner validity at every TaskContext/effect boundary, even before the
 * accepted ID has been returned. Binding synchronously revokes an accepted/queued ID on cancellation.
 */
internal class NativeCommandAuthority(val background: Boolean, private val owner: Job?) :
    AbstractCoroutineContextElement(Key), AutoCloseable {
    companion object Key : CoroutineContext.Key<NativeCommandAuthority>
    val isActive: Boolean get() = owner?.isActive != false
    private var registration: DisposableHandle? = null

    @OptIn(InternalCoroutinesApi::class)
    fun bind(id: TaskId, cancel: (TaskId) -> Unit) {
        // onCancelling is essential: ordinary completion handlers wait for child cleanup.
        registration = owner?.invokeOnCompletion(onCancelling = true, invokeImmediately = true) {
            if (!isActive) cancel(id)
        }
        if (!isActive) cancel(id) // also covers an already completed owner
    }

    override fun close() { registration?.dispose() }
}
