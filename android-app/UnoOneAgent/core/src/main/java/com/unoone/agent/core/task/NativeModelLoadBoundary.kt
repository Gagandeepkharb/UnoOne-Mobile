package com.unoone.agent.core.task

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Wrap the WHOLE suspend native call, including its dispatcher return hop, inside the owner.
 * No NonCancellable allocation or ticket capture. Cleanup must be close-only and ACK checked;
 * native adapters retain/quarantine ownership if their close fails. Do not swallow cancellation.
 */
object NativeModelLoadBoundary {
    /** Called AFTER hashing and again at each allocator (after native-operation queue waits).
     * Authority is the captured transaction, never a new selection or child-Job lease.
     * This is a live policy observation, not an OS memory reservation. */
    fun beforeAllocation(checkCapturedAuthority: () -> Unit, admissionError: () -> String?) {
        checkCapturedAuthority()
        admissionError()?.let { error("Fresh native admission denied: $it") }
        checkCapturedAuthority()
    }

    suspend fun <T> run(
        checkAuthority: suspend () -> Unit,
        load: suspend () -> T,
        succeeded: (T) -> Boolean,
        publish: (T) -> Unit,
        close: suspend () -> Boolean
    ): T {
        checkAuthority()
        var cleanupAttempted = false
        try {
            val result = load()
            currentCoroutineContext().ensureActive()
            checkAuthority()
            if (succeeded(result)) {
                publish(result)
                currentCoroutineContext().ensureActive()
            } else {
                cleanupAttempted = true
                check(close()) { "Failed native load did not acknowledge close; allocation retained/quarantined" }
            }
            return result
        } catch (failure: Throwable) {
            try {
                if (!cleanupAttempted) check(close()) { "Cancelled/revoked native load did not acknowledge close; allocation retained/quarantined" }
            } catch (cleanup: Throwable) { if (cleanup !== failure) failure.addSuppressed(cleanup) }
            throw failure
        }
    }
}
