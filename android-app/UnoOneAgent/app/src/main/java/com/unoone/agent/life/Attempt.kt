package com.unoone.agent.life

/**
 * runCatching that never swallows a cancellation: a Stop must always get through a storage
 * read or a hook. Everything else is contained and reported as a failure.
 */
internal inline fun <T> attempt(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (cancel: kotlinx.coroutines.CancellationException) {
    throw cancel
} catch (e: Exception) {
    Result.failure(e)
}
