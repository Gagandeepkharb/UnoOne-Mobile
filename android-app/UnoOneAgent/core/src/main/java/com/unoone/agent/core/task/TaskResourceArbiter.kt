package com.unoone.agent.core.task

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Use ProcessTaskResources, never one arbiter per task. Does not acquire native operationMutex. */
class TaskResourceArbiter internal constructor(private val model: Boolean) {
    class Lease internal constructor(val owner: TaskId, internal val valid: () -> Unit) {
        internal var job: Job? = null
        @Volatile internal var live = true
        @Volatile internal var released = false
        fun checkActive() { check(live) { "Lease revoked or released" }; valid() }
    }
    private class UiElement(val lease: Lease) : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<UiElement>
    }
    private class ModelElement(val lease: Lease) : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<ModelElement>
    }
    /** Close-only scope: does not rebind or revive the ordinary lease's Job/authority. */
    private class CleanupElement(val lease: Lease) : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<CleanupElement>
        var job: Job? = null
    }
    private val mutex = Mutex()
    private val ownerLock = Any()
    private var active: Lease? = null
    suspend fun <T> withLease(owner: TaskId, checkActive: () -> Unit, block: suspend (Lease) -> T): T {
        val ctx = currentCoroutineContext()
        check(ctx[CleanupElement] == null) { "Cleanup cannot acquire normal work authority" }
        val existing = if (model) ctx[ModelElement]?.lease else ctx[UiElement]?.lease
        if (existing != null) {
            require(existing.owner == owner && existing.job === ctx[Job]) { "Inherited/concurrent or wrong-owner lease rejected" }
            existing.checkActive(); checkActive()
            return block(existing)
        }
        check(model || ctx[ModelElement] == null) { "Resource order must be UI then model" }
        mutex.lock()
        val lease = Lease(owner, checkActive)
        try {
            ctx.ensureActive(); checkActive()
            synchronized(ownerLock) { active = lease }
            val element: CoroutineContext = if (model) ModelElement(lease) else UiElement(lease)
            return withContext(element) {
                lease.job = currentCoroutineContext()[Job]
                lease.checkActive()
                block(lease)
            }
        } finally {
            synchronized(ownerLock) { lease.live = false; lease.released = true; if (active === lease) active = null }
            mutex.unlock()
        }
    }
    /** Special restore capabilities still cannot turn a close-only scope into allocation. */
    suspend fun checkNotCleanup() {
        check(currentCoroutineContext()[CleanupElement] == null) { "Cleanup has no load/inference authority" }
    }

    /** Native wrappers may reuse only the lease of this exact coroutine, never a child Job. */
    suspend fun currentLease(): Lease? {
        val ctx = currentCoroutineContext()
        check(ctx[CleanupElement] == null) { "Cleanup has no load/inference authority" }
        val lease = (if (model) ctx[ModelElement]?.lease else ctx[UiElement]?.lease) ?: return null
        require(lease.job === ctx[Job]) { "Inherited/concurrent lease rejected" }
        lease.checkActive()
        return lease
    }

    /**
     * Enter only from the exact owner coroutine, including its cancelled finally block.
     * Exclusion stays held until close ACK/quarantine returns. NonCancellable is confined to
     * this close-only scope; inherited child Jobs cannot capture it or use ordinary leases.
     */
    suspend fun <T> withCleanupLease(owner: TaskId, block: suspend () -> T): T {
        check(model) { "Close-only leases are model resources" }
        val ctx = currentCoroutineContext()
        val cleanup = ctx[CleanupElement]
        if (cleanup != null) {
            require(cleanup.lease.owner == owner && cleanup.job === ctx[Job]) { "Inherited cleanup rejected" }
            synchronized(ownerLock) { check(active === cleanup.lease && !cleanup.lease.released) }
            return block()
        }
        val lease = ctx[ModelElement]?.lease
        if (lease == null) return withContext(NonCancellable) {
            withLease(owner, {}) { withCleanupLease(owner, block) }
        }
        require(lease.owner == owner && lease.job === ctx[Job]) { "Inherited/concurrent cleanup rejected" }
        synchronized(ownerLock) { check(active === lease && !lease.released) }
        val permit = CleanupElement(lease)
        return withContext(NonCancellable + permit) {
            permit.job = currentCoroutineContext()[Job]
            block()
        }
    }

    /** Identity lookup only for close entry; never validates work authority. */
    suspend fun cleanupOwner(): TaskId? {
        val ctx = currentCoroutineContext()
        ctx[CleanupElement]?.let {
            require(it.job === ctx[Job]) { "Inherited cleanup rejected" }
            return it.lease.owner
        }
        val lease = ctx[ModelElement]?.lease ?: return null
        require(lease.job === ctx[Job]) { "Inherited/concurrent cleanup rejected" }
        return lease.owner
    }

    /** Cancel only a matching owner. Never calls global native cancel on an unrelated task. */
    fun cancelOwner(owner: TaskId): Boolean = synchronized(ownerLock) {
        val lease = active?.takeIf { it.owner == owner } ?: return@synchronized false
        lease.live = false
        lease.job?.cancel()
        true
    }
    fun owner(): TaskId? = synchronized(ownerLock) { active?.owner }
}
object ProcessTaskResources {
    val ui = TaskResourceArbiter(model = false)
    val model = TaskResourceArbiter(model = true)
}
