package com.unoone.agent.voice.tts

import com.unoone.agent.core.model.Result
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

/** Duration-based completion estimate, not proof that a speaker produced audible sound. */
internal suspend fun awaitPcmPlayback(
    timeoutMs: Long,
    isCurrent: () -> Boolean,
    finish: () -> Unit,
    start: suspend () -> Pair<Result<Unit>, Long>
): Result<Unit> = try {
    val (result, playbackMs) = start()
    when {
        result is Result.Error -> result
        !isCurrent() -> Result.Error("Speech interrupted")
        else -> {
            val duration = playbackMs.coerceAtLeast(0L).coerceAtMost(Long.MAX_VALUE - 100L) + 100L
            delay(minOf(duration, timeoutMs.coerceAtLeast(0L)))
            when {
                !isCurrent() -> Result.Error("Speech interrupted")
                duration > timeoutMs -> Result.Error("Speech playback timed out before completion")
                else -> Result.Success(Unit)
            }
        }
    }
} finally {
    finish()
}

/**
 * Prepare at most one further chunk, and only after this chunk has started.
 * The player is always serial. Cancellation drains non-interruptible native
 * work under the caller's lock, and a stale result never enters playback.
 */
internal suspend fun <T> playPcmSequence(
    chunks: List<String>,
    timeoutMs: Long,
    allowed: () -> Boolean,
    prepare: suspend (String) -> Result<T>,
    start: suspend (T) -> Pair<Result<Unit>, Long>,
    finish: () -> Unit
): Result<Unit> = coroutineScope {
    if (chunks.isEmpty()) return@coroutineScope Result.Error("Nothing to read aloud")
    var pending: Deferred<Result<T>>? = null
    try {
        for ((index, chunk) in chunks.withIndex()) {
            ensureActive()
            if (!allowed()) return@coroutineScope Result.Error("Speech interrupted")
            val audio = when (val ready = pending?.await() ?: prepare(chunk)) {
                is Result.Error -> return@coroutineScope ready
                is Result.Success -> ready.data
            }
            pending = null
            ensureActive()
            if (!allowed()) return@coroutineScope Result.Error("Speech interrupted")
            val result = awaitPcmPlayback(timeoutMs, allowed, finish) {
                val started = start(audio)
                if (started.first.isSuccess && index < chunks.lastIndex && allowed()) {
                    pending = async {
                        if (allowed()) prepare(chunks[index + 1])
                        else Result.Error("Speech interrupted")
                    }
                }
                started
            }
            if (result is Result.Error) return@coroutineScope result
        }
        Result.Success(Unit)
    } finally {
        pending?.cancel()
    }
}
