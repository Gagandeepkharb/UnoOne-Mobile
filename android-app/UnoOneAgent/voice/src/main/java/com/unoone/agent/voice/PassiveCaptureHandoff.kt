package com.unoone.agent.voice

import java.util.concurrent.atomic.AtomicReference
import com.unoone.agent.core.model.Result
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * A pause is a capability, not a boolean: stale cleanup cannot resume a successor.
 *
 * 2026-12-19 owner cure (voice lane deadlock): a claimant that died without running its
 * finally (crashed run, cancelled supervisor, leaked lease) used to hold the pause forever —
 * the wake lane stayed silent while the notification kept saying "Mic active", and every new
 * capture got "Microphone busy". Every claim now carries a liveness probe (the claimant's Job),
 * and the wake loop reaps a dead claim automatically, so the mic always comes back.
 */
class PassiveCaptureHandoff {
    private class Owner(val token: Any, val alive: (() -> Boolean)?)

    private val owner = AtomicReference<Owner?>(null)

    fun claim(token: Any, alive: (() -> Boolean)? = null): Boolean =
        owner.compareAndSet(null, Owner(token, alive))
    fun paused(): Boolean = owner.get() != null
    fun owns(token: Any): Boolean = owner.get()?.token === token
    fun release(token: Any): Boolean {
        val had = owner.get()
        return had != null && had.token === token && owner.compareAndSet(had, null)
    }
    suspend fun acknowledge(token: Any, halt: suspend () -> Boolean): Boolean =
        owns(token) && halt() && owns(token)

    /**
     * True when a dead claimant was reaped and the pause is free again.
     * A claimant whose liveness probe is null is never assumed dead (it may outlive any single Job).
     */
    fun reapIfDead(): Boolean {
        val had = owner.get() ?: return false
        val probe = had.alive ?: return false
        if (!probe() && owner.compareAndSet(had, null)) return true
        return false
    }
}

/** Enqueued speech retains the Stop epoch; finally never resets successor accounting. */
class QueuedSpeechGeneration {
    private val epoch = java.util.concurrent.atomic.AtomicLong(0)
    fun capture(): Long = epoch.get()
    fun current(token: Long): Boolean = token == epoch.get()
    fun stop() { epoch.incrementAndGet() }

    // The engine lock covers a single utterance. Keep a whole answer together so
    // another reply or a due reminder cannot splice words between its sentences.
    private val playback = Mutex()
    internal suspend fun session(token: Long, run: suspend () -> Result<Unit>): Result<Unit> =
        playback.withLock {
            if (!current(token)) return@withLock Result.Error("Speech stopped")
            val result = run()
            if (current(token)) result else Result.Error("Speech stopped")
        }

    internal suspend fun play(token: Long, chunks: List<String>,
        speak: suspend (String) -> Result<Unit>): Result<Unit> = session(token) {
        if (chunks.isEmpty()) return@session Result.Error("Nothing to read aloud")
        for (chunk in chunks) {
            if (!current(token)) return@session Result.Error("Speech stopped")
            val result = speak(chunk)
            if (result is Result.Error) return@session result
        }
        Result.Success(Unit)
    }
}
