package com.unoone.agent.voice

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** One owner from caller admission through JNI, durable commit, adoption and rejected cleanup.
 * Capture the caller context BEFORE IO: checking only the IO Job misses return-hop cancellation.
 * No suspensions between the last ownership check, durable publication and runtime adoption.
 * Cancellation AFTER commit never rolls back someone else's committed state.
 */
class SpeechTransactionOwner(private val generation: () -> Long) {
    private val mutex = Mutex()

    /** Close-only cleanup has exclusion but cannot be revoked by Stop/caller cancellation. */
    suspend fun <T> close(action: () -> T): T = withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
        mutex.withLock { action() }
    }
    suspend fun <T> run(action: suspend (checkOwner: () -> Unit) -> T): T {
        val caller = currentCoroutineContext()
        val epoch = generation()
        return mutex.withLock {
            withContext(Dispatchers.IO) {
                val io = currentCoroutineContext()
                val checkOwner = {
                    caller.ensureActive()
                    io.ensureActive()
                    if (generation() != epoch) throw CancellationException("Speech owner revoked by Stop")
                }
                checkOwner()
                action(checkOwner)
            }
        }
    }
}
