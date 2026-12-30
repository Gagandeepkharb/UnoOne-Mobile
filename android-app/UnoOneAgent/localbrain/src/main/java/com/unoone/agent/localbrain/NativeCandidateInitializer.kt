package com.unoone.agent.localbrain

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Local candidate ownership before publication. Native construction/init may ignore cancellation.
 * Rejected candidates are closed synchronously; a throwing close is retained and quarantined,
 * never retried or replaced by a fallback allocation. Return-hop cleanup remains the outer
 * NativeModelLoadBoundary's responsibility (this helper cannot observe its caller's return hop).
 */
internal object NativeCandidateInitializer {
    suspend fun <T : Any> create(
        construct: () -> T,
        initialize: (T) -> Unit,
        closeRejected: (T) -> Unit,
        retainUnclosed: (T) -> Unit
    ): T {
        currentCoroutineContext().ensureActive()
        var candidate: T? = null
        try {
            candidate = construct()
            currentCoroutineContext().ensureActive()
            initialize(candidate)
            currentCoroutineContext().ensureActive()
            return candidate
        } catch (failure: Throwable) {
            candidate?.let {
                try { closeRejected(it) }
                catch (cleanup: Throwable) {
                    retainUnclosed(it)
                    if (cleanup !== failure) failure.addSuppressed(cleanup)
                }
            }
            throw failure
        }
    }
}
