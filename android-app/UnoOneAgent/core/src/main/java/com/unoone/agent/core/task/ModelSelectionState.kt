package com.unoone.agent.core.task

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

/** Process selection authority. Lock order is model -> short selection lock, NEVER the reverse.
 * A snapshot is an identity capability: A -> B -> A does not revive an old A request.
 * Initial resolution does not await model ownership and must not run native operations.
 */
class ModelSelectionState<T>(private val model: TaskResourceArbiter = ProcessTaskResources.model) {
    class Snapshot<T> internal constructor(val epoch: Long, val spec: T)
    private val selection = Mutex()
    @Volatile private var selected: Snapshot<T>? = null
    @Volatile private var persistenceUncertain = false

    private fun requireCertain() {
        check(!persistenceUncertain) { "Brain selection persistence is uncertain; restart required before loading" }
    }

    fun current(): Snapshot<T>? { requireCertain(); return selected }
    suspend fun resolve(initialize: () -> T): Snapshot<T> = selection.withLock {
        requireCertain()
        selected ?: try {
            Snapshot(0, initialize()).also { selected = it }
        } catch (failure: ModelSelectionPersistenceException) {
            if (!failure.restored) persistenceUncertain = true
            throw failure
        }
    }
    fun capture(expected: T): Snapshot<T> = requireNotNull(current()) { "Selection is not initialized" }.also {
        check(it.spec == expected) { "Selected model changed; request a new load" }
    }
    suspend fun checkCurrent(request: Snapshot<T>) {
        requireNotNull(model.currentLease()) { "Selection validation requires exact model owner" }
        currentCoroutineContext().ensureActive()
        selection.withLock { requireCertain(); check(selected === request) { "Model selection epoch changed" } }
    }

    /** Cancel/join may need model cleanup authority, so it MUST precede acquiring either lock. */
    suspend fun replace(
        value: T,
        cancelPending: suspend () -> Unit,
        checkActive: () -> Unit,
        beforePublish: suspend () -> Unit,
        persist: (T) -> Unit
    ): Snapshot<T> {
        check(model.cleanupOwner() == null) { "Selection must start outside a model transaction" }
        requireCertain()
        cancelPending()
        return model.withLease(TaskId(UUID.randomUUID().toString()), checkActive) {
            requireCertain()
            beforePublish() // acknowledged native close, with no selection lock held
            selection.withLock {
                currentCoroutineContext().ensureActive()
                checkActive()
                try {
                    persist(value)
                } catch (failure: Throwable) {
                    // A failed SharedPreferences commit may already have mutated memory.
                    // Only the persistence seam's acknowledged exact restoration preserves A.
                    if (failure !is ModelSelectionPersistenceException || !failure.restored) {
                        persistenceUncertain = true
                    }
                    throw failure
                }
                Snapshot((selected?.epoch ?: -1) + 1, value).also { selected = it }
            }
        }
    }
}

/** Failure is not evidence that the previous preference survived. */
class ModelSelectionPersistenceException internal constructor(
    val restored: Boolean,
    cause: Throwable
) : IllegalStateException(
    if (restored) "Could not persist brain selection; exact previous selection restored"
    else "Brain selection persistence is uncertain; restart required before loading",
    cause
)

/** Production preference transaction seam. Both callbacks are synchronous: restoration cannot
 * escape the caller's exact model/selection owner. Null represents an absent preference key.
 * A false/throwing commit may have changed memory, so even that path must restore and verify.
 * Once restoration is uncertain, all readers/writers remain blocked for this process lifetime.
 */
class ModelSelectionPersistence(
    private val read: () -> String?,
    private val commit: (String?) -> Boolean
) {
    private var uncertain = false

    @Synchronized fun current(): String? {
        check(!uncertain) { "Brain selection persistence is uncertain; restart required before loading" }
        return read()
    }

    @Synchronized fun set(value: String) {
        val previous = current()
        try {
            check(commit(value)) { "Brain selection commit failed" }
            check(read() == value) { "Brain selection commit readback mismatch" }
        } catch (failure: Throwable) {
            var restored = false
            try {
                check(commit(previous)) { "Brain selection restoration commit failed" }
                check(read() == previous) { "Brain selection restoration readback mismatch" }
                restored = true
            } catch (restore: Throwable) {
                if (restore !== failure) failure.addSuppressed(restore)
            }
            uncertain = !restored
            throw ModelSelectionPersistenceException(restored, failure)
        }
    }
}
